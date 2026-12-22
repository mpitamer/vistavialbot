/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.dgt;

import es.vistavial.adapters.dgt.DatexReader.Batch;
import es.vistavial.adapters.dgt.DatexReader.Row;
import es.vistavial.domain.Camera;
import es.vistavial.domain.Direction;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.domain.Panel;
import es.vistavial.domain.Roads;
import es.vistavial.domain.Severity;
import es.vistavial.ports.TrafficSource;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.xml.stream.XMLStreamException;

/** Interpretación de las publicaciones DATEX II 3.7 del Punto de Acceso Nacional de la DGT. */
public final class DgtParsers {

    /** Espacios en blanco seguidos. */
    private static final Pattern SPACES = Pattern.compile("\\s+");

    /** Campos DATEX II que describen la naturaleza de una incidencia, por orden de especificidad. */
    private static final List<String> DETAIL_FIELDS = List.of("roadOrCarriagewayOrLaneManagementType", "accidentType",
            "abnormalTrafficType", "winterDrivingManagementType", "poorEnvironmentType",
            "environmentalObstructionType", "obstructionType", "vehicleObstructionType", "infrastructureDamageType",
            "nonWeatherRelatedRoadConditionType", "roadMaintenanceType", "speedManagementType",
            "generalInstructionToRoadUsersType", "trafficConstrictionType", "laneUsage", "carriageway");

    /** Valores sin información útil para el usuario. */
    private static final Set<String> IGNORED = Set.of("unspecifiedCarriageway", "mainCarriageway", "unknown", "other",
            "allLanesCompleteCarriageway", "anyVehicle",
            "incident");

    /** Clase de utilidades: no se instancia. */
    private DgtParsers() {
    }

    /**
     * Coordenadas de la fila dentro del ámbito indicado ({@code ""} o {@code "from."}), o {@code null} si
     * faltan.
     *
     * @param r fila
     * @param scope prefijo del ámbito
     * @return el punto, o {@code null}
     */
    private static GeoPoint point(Row r, String scope) {
        double lat = r.number(scope + "latitude");
        double lon = r.number(scope + "longitude");
        return Double.isFinite(lat) && Double.isFinite(lon) ? new GeoPoint(lat, lon) : null;
    }

    /**
     * Publicación de cámaras ({@code DevicePublication/camaras_datex2_v37.xml}).
     *
     * @param in contenido XML
     * @return las cámaras y la fecha de publicación
     * @throws XMLStreamException si el documento no es válido
     */
    public static Batch<Camera> cameras(InputStream in) throws XMLStreamException {
        return DatexReader.read(in, "device", "DevicePublication", r -> {
            String id = r.first("device@id");
            String url = r.first("deviceUrl");
            String road = ExternalText.label(r.first("roadName"));
            GeoPoint point = point(r, "");
            if (!r.first("typeOfDevice").equalsIgnoreCase("camera") || !usableId(id) || road.isBlank()
                    || !url.startsWith("http") || point == null) {
                return null;
            }
            return new Camera(id, road, r.number("kilometerPoint"),
                    Direction.parse(r.first("tpegDirectionRoad", "tpegDirection")), point,
                    r.first("roadDestination"), ExternalText.label(r.first("province")), url, TrafficSource.DGT);
        });
    }

    /**
     * Indica si el identificador de una cámara cabe en la acción de un botón (véase
     * {@link ExternalText#label}).
     *
     * @param id identificador
     * @return {@code true} si se puede usar
     */
    private static boolean usableId(String id) {
        return !id.isBlank() && ExternalText.label(id).equals(id);
    }

    /**
     * Ubicación de los paneles de mensaje variable ({@code DevicePublication/vms_datex2_v37.xml}).
     *
     * @param in contenido XML
     * @return los paneles y la fecha de publicación
     * @throws XMLStreamException si el documento no es válido
     */
    public static Batch<Panel> panels(InputStream in) throws XMLStreamException {
        return DatexReader.read(in, "device", "DevicePublication", r -> {
            GeoPoint point = point(r, "");
            String id = r.first("device@id");
            if (point == null || id.isBlank()) {
                return null;
            }
            return new Panel(id, r.first("roadName"), r.number("kilometerPoint"),
                    Direction.parse(r.first("tpegDirectionRoad", "tpegDirection")), point, r.first("province"));
        });
    }

    /**
     * Mensaje activo de un panel.
     *
     * @param id identificador del panel
     * @param text mensaje, con las líneas unidas
     */
    public record PanelText(String id, String text) {
    }

    /**
     * Mensajes de los paneles ({@code VmsPublication/datex2_v37.xml}), uno por panel: las líneas sin texto se
     * omiten, así que un panel apagado queda con el mensaje vacío.
     *
     * @param in contenido XML
     * @return los mensajes y la fecha de publicación
     * @throws XMLStreamException si el documento no es válido
     */
    public static Batch<PanelText> panelMessages(InputStream in) throws XMLStreamException {
        return DatexReader.read(in, "vmsControllerStatus", "VmsPublication", r -> {
            String id = r.first("vmsControllerReference@id");
            String text = r.all("textLine").stream()
                    .map(line -> SPACES.matcher(line).replaceAll(" ").strip())
                    .filter(line -> !line.isEmpty())
                    .distinct()
                    .collect(Collectors.joining(" · "));
            return new PanelText(id, text);
        });
    }

    /**
     * Resultado de interpretar una {@code situation}.
     *
     * @param incidents incidencias vigentes (una por carretera afectada); vacía si la situación está
     * suspendida, aún no ha empezado o ya terminó
     * @param valid     la situación tiene identificador y se pudo interpretar; distingue «sin incidencias
     * vigentes» (un parte válido) de «documento ilegible» (un error)
     */
    record Situation(List<Incident> incidents, boolean valid) {
    }

    /**
     * Incidencias ({@code SituationPublication/datex2_v37.xml}) vigentes en {@code now}.
     *
     * <p>La vigencia se decide <b>registro a registro</b> ({@code situationRecord}): una situación puede
     * reunir un registro ya terminado y otro abierto, y solo los vigentes cuentan para el tramo, los
     * detalles, la gravedad y el horario.
     * Un parte en el que ninguna situación está vigente es válido y devuelve una lista vacía.
     *
     * @param in contenido XML
     * @param now instante con el que se decide la vigencia
     * @return las incidencias vigentes y la fecha de publicación
     * @throws XMLStreamException si el documento no es una publicación de situaciones o ninguna situación se
     * puede interpretar
     */
    public static Batch<Incident> incidents(InputStream in, Instant now) throws XMLStreamException {
        var batch = DatexReader.read(in, "situation", "situationRecord", "SituationPublication",
                r -> situation(r, now));
        if (!batch.rows().isEmpty() && batch.rows().stream().noneMatch(Situation::valid)) {
            throw new XMLStreamException("Ninguna situación interpretable de " + batch.rows().size());
        }
        var current = batch.rows().stream().flatMap(sit -> sit.incidents().stream()).toList();
        return new Batch<>(current, batch.published());
    }

    /** Separación máxima, en km, entre los tramos de dos registros para considerarlos el mismo tramo afectado. */
    static final double SAME_SECTION_GAP_KM = 1;

    /**
     * Un registro vigente con su ubicación ya interpretada.
     *
     * @param row       el registro
     * @param id        identificador del registro publicado por la fuente
     * @param road      clave de la carretera
     * @param direction sentido afectado
     * @param lo        PK menor del tramo, o {@code NaN}
     * @param hi        PK mayor del tramo, o {@code NaN}
     */
    private record Part(Row row, String id, String road, Direction direction, double lo, double hi) {
    }

    /**
     * Convierte una {@code situation} en incidencias a partir de sus registros vigentes.
     *
     * <p>Los registros que describen <b>el mismo tramo</b> (misma carretera y sentido, y PK solapados o a
     * menos de {@link #SAME_SECTION_GAP_KM}) se reúnen en una incidencia: detalles de todos, gravedad máxima,
     * horario más amplio.
     * Los que describen tramos distintos, aunque sean de la misma carretera, dan incidencias separadas, cada
     * una con su propia ubicación: reunir un tramo en el PK 10 y otro en el 80 dejaría sin aviso a quien está
     * en el 80, y rellenar el hueco declararía afectados kilómetros sin evidencia.
     *
     * <p>El identificador de cada incidencia es {@code situación/registro}, con el registro de menor
     * identificador del tramo: no depende del orden del XML ni de que la situación tenga otros tramos, de
     * modo que los avisos ya enviados se siguen reconociendo aunque aparezcan o desaparezcan tramos hermanos.
     * Los registros sin identificador usan uno de respaldo ({@link #fallbackId}).
     *
     * @param r fila de la {@code situation}, con un {@code situationRecord} por subfila
     * @param now instante con el que se decide la vigencia
     * @return la situación con sus incidencias
     */
    static Situation situation(Row r, Instant now) {
        String id = r.first("situation@id", "situationRecord@id");
        if (id.isBlank()) {
            return new Situation(List.of(), false);
        }
        List<Row> records = r.parts().isEmpty() ? List.of(r) : r.parts();
        var parts = new ArrayList<Part>();
        for (Row record : records) {
            if (active(record, now)) {
                double from = record.number("from.kilometerPoint", "kilometerPoint");
                double to = record.number("to.kilometerPoint");
                double lo = Double.isFinite(to) ? Math.min(from, to) : from;
                double hi = Double.isFinite(to) ? Math.max(from, to) : from;
                String recordId = record.first("situationRecord@id");
                String road = Roads.key(road(record, r));
                Direction direction = Direction.parse(record.first("tpegDirectionRoad", "tpegDirection"));
                if (recordId.isBlank()) {
                    recordId = fallbackId(road, direction, lo, record);
                }
                parts.add(new Part(record, recordId, road, direction, lo, hi));
            }
        }
        var incidents = new ArrayList<Incident>();
        for (List<Part> section : sections(parts)) {
            String first = section.stream().map(Part::id).min(DgtParsers::compareIds).orElse(id);
            incidents.add(incident(id + "/" + first, section, r));
        }
        return new Situation(List.copyOf(incidents), true);
    }

    /**
     * Agrupa los registros por tramo: misma carretera y sentido, y PK solapados o casi contiguos.
     * Los registros sin PK forman cada uno su propio tramo.
     *
     * @param parts registros vigentes de la situación
     * @return los tramos, cada uno con sus registros
     */
    private static List<List<Part>> sections(List<Part> parts) {
        var byRoad = new LinkedHashMap<String, List<Part>>();
        for (Part part : parts) {
            byRoad.computeIfAbsent(part.road() + "|" + part.direction(), k -> new ArrayList<>()).add(part);
        }
        var sections = new ArrayList<List<Part>>();
        for (List<Part> group : byRoad.values()) {
            var located = group.stream().filter(pt -> Double.isFinite(pt.lo()))
                    .sorted(Comparator.comparingDouble(Part::lo).thenComparing(Part::id)).toList();
            List<Part> current = null;
            double reach = Double.NEGATIVE_INFINITY;
            for (Part part : located) {
                if (current == null || part.lo() > reach + SAME_SECTION_GAP_KM) {
                    current = new ArrayList<>();
                    sections.add(current);
                    reach = part.hi();
                }
                current.add(part);
                reach = Math.max(reach, part.hi());
            }
            group.stream().filter(pt -> !Double.isFinite(pt.lo())).forEach(pt -> sections.add(List.of(pt)));
        }
        return sections;
    }

    /**
     * Identidad de respaldo de un registro que no publica su identificador: carretera, sentido y PK inicial
     * (o, sin PK, la posición redondeada), por ejemplo {@code A6:UP:10.0}.
     * No depende del orden del documento ni de los demás tramos, así que dos tramos sin identificador no
     * comparten clave de aviso.
     * Si el PK de ese tramo cambia entre un parte y otro, se considera una incidencia nueva (la fuente no da
     * otra forma de saber que es la misma).
     *
     * @param road carretera del tramo
     * @param direction sentido del tramo
     * @param lo PK inicial, o {@code NaN}
     * @param record registro, para la posición si no hay PK
     * @return la identidad de respaldo
     */
    static String fallbackId(String road, Direction direction, double lo, Row record) {
        String where;
        if (Double.isFinite(lo)) {
            where = String.valueOf(Math.round(lo * 1000) / 1000.0);
        } else {
            GeoPoint p = point(record, "from.") != null ? point(record, "from.") : point(record, "");
            where = p == null ? "?" : Math.round(p.lat() * 1e4) / 1e4 + "," + Math.round(p.lon() * 1e4) / 1e4;
        }
        return road + ":" + direction.name() + ":" + where;
    }

    /**
     * Compara identificadores de registro numéricamente si lo son (la DGT usa números) y si no, como texto.
     *
     * @param a un identificador
     * @param b el otro
     * @return negativo, cero o positivo, como {@link Comparable#compareTo}
     */
    private static int compareIds(String a, String b) {
        try {
            return Long.compare(Long.parseLong(a), Long.parseLong(b));
        } catch (NumberFormatException e) {
            return a.compareTo(b);
        }
    }

    /**
     * Indica si un registro está vigente en {@code now}: no está suspendido, ya empezó y no ha terminado.
     * Un registro sin fecha de fin sigue vigente.
     *
     * @param record registro
     * @param now instante de referencia
     * @return {@code true} si está vigente
     */
    static boolean active(Row record, Instant now) {
        var status = record.all("validityStatus");
        if (!status.isEmpty() && status.stream().allMatch("suspended"::equals)) {
            return false;
        }
        Instant start = earliest(record.all("overallStartTime"));
        Instant end = latest(record.all("overallEndTime"));
        return (start == null || !start.isAfter(now)) && (end == null || end.isAfter(now));
    }

    /**
     * Carretera de un registro o, si no la indica, la de la situación.
     *
     * @param record registro
     * @param situation situación a la que pertenece
     * @return la carretera, o cadena vacía
     */
    private static String road(Row record, Row situation) {
        String road = record.first("roadName", "roadNumber");
        return ExternalText.label(road.isBlank() ? situation.first("roadName", "roadNumber") : road);
    }

    /**
     * Reúne en una incidencia los registros vigentes de un mismo tramo.
     * El tramo va del PK menor al mayor de todos sus registros, con la posición publicada en cada extremo;
     * los detalles, la gravedad y el comentario son los de todos.
     *
     * @param id        identificador de la incidencia
     * @param section   registros del tramo, al menos uno, ordenados por PK
     * @param situation la situación completa, para los datos comunes que no estén en los registros
     * @return la incidencia
     */
    private static Incident incident(String id, List<Part> section, Row situation) {
        var records = section.stream().map(Part::row).toList();
        Row first = records.getFirst();
        var details = details(records);
        Extent extent = extent(section, records);
        Severity severity = severity(records, situation);
        Instant start = records.stream().map(rec -> earliest(rec.all("overallStartTime"))).filter(Objects::nonNull)
                .min(Instant::compareTo).orElse(null);
        // Si algún registro vigente no tiene fin, la incidencia tampoco lo tiene.
        boolean open = records.stream().anyMatch(rec -> latest(rec.all("overallEndTime")) == null);
        Instant end = open ? null : records.stream().map(rec -> latest(rec.all("overallEndTime")))
                .max(Instant::compareTo).orElse(null);
        var comments = new LinkedHashSet<String>();
        records.forEach(rec -> comments.addAll(concat(rec.all("generalPublicComment.value"), rec.all("comment.value"))));
        double hi = Double.isFinite(extent.hi()) ? extent.hi() : extent.lo();
        return new Incident(id, road(first, situation), extent.lo(), hi, section.getFirst().direction(), extent.from(),
                first.first("from.municipality", "municipality"),
                    ExternalText.label(first.first("from.province", "province")),
                DatexVocabulary.classify(details), List.copyOf(details), severity, start, end,
                String.join(" ", comments), TrafficSource.DGT, extent.to());
    }

    /**
     * Naturaleza de las incidencias de un tramo: los campos de {@link #DETAIL_FIELDS} de todos sus registros
     * o, si no hay ninguno útil, sus causas.
     *
     * @param records registros del tramo
     * @return los códigos DATEX II, sin repetir y en orden de aparición
     */
    private static LinkedHashSet<String> details(List<Row> records) {
        var details = new LinkedHashSet<String>();
        for (Row record : records) {
            for (String field : DETAIL_FIELDS) {
                record.all(field).stream().filter(v -> !IGNORED.contains(v)).forEach(details::add);
            }
        }
        if (details.isEmpty()) {
            records.forEach(rec -> rec.all("causeType").stream().filter(v -> !IGNORED.contains(v))
                    .forEach(details::add));
        }
        return details;
    }

    /**
     * Extremos de un tramo, en PK y en posición.
     *
     * @param lo PK menor
     * @param hi PK mayor ({@code NaN} si no se conoce)
     * @param from posición del PK menor
     * @param to posición del PK mayor, o {@code null}
     */
    private record Extent(double lo, double hi, GeoPoint from, GeoPoint to) {
    }

    /**
     * Punto publicado con PK y posición.
     *
     * @param pk punto kilométrico
     * @param at posición
     */
    private record Located(double pk, GeoPoint at) {
    }

    /**
     * Puntos de los registros que publican a la vez PK y posición, en el orden en que aparecen: los de origen
     * ({@code from.}), destino ({@code to.}) y sin ámbito de cada registro.
     *
     * @param records registros del tramo
     * @return los puntos
     */
    private static List<Located> located(List<Row> records) {
        var located = new ArrayList<Located>();
        for (Row record : records) {
            for (String scope : List.of("from.", "to.", "")) {
                double pk = record.number(scope + "kilometerPoint");
                GeoPoint at = point(record, scope);
                if (Double.isFinite(pk) && at != null) {
                    located.add(new Located(pk, at));
                }
            }
        }
        return located;
    }

    /**
     * Extremos del tramo: la posición del PK menor y la del mayor entre todos los puntos publicados.
     * Si ningún PK tiene posición, la posición publicada del primer registro y los PK del tramo.
     *
     * @param section tramo, ordenado por PK
     * @param records registros del tramo
     * @return los extremos
     */
    private static Extent extent(List<Part> section, List<Row> records) {
        List<Located> located = located(records);
        if (!located.isEmpty()) {
            // En caso de empate se queda el primero publicado.
            Located from = located.stream().min(Comparator.comparingDouble(Located::pk)).orElseThrow();
            Located to = located.stream().max(Comparator.comparingDouble(Located::pk)).orElseThrow();
            return new Extent(from.pk(), to.pk(), from.at(), to.at());
        }
        Row first = records.getFirst();
        double sectionLo = section.getFirst().lo();
        return new Extent(sectionLo, section.stream().mapToDouble(Part::hi).max().orElse(sectionLo),
                point(first, "from.") != null ? point(first, "from.") : point(first, ""), point(first, "to."));
    }

    /**
     * Gravedad de un tramo: la mayor de sus registros y de la situación.
     *
     * @param records registros del tramo
     * @param situation situación completa
     * @return la gravedad
     */
    private static Severity severity(List<Row> records, Row situation) {
        Severity severity = Severity.UNKNOWN;
        for (Row record : records) {
            for (String s : record.all("severity")) {
                severity = severity.max(Severity.parse(s));
            }
        }
        for (String s : situation.all("overallSeverity")) {
            severity = severity.max(Severity.parse(s));
        }
        return severity;
    }

    /**
     * La fecha más temprana de la lista, o {@code null} si no hay ninguna válida.
     *
     * @param values fechas en ISO 8601
     * @return la fecha, o {@code null}
     */
    private static Instant earliest(List<String> values) {
        return values.stream().map(DatexReader::parseInstant).filter(Objects::nonNull).min(Instant::compareTo)
                .orElse(null);
    }

    /**
     * La fecha más tardía de la lista, o {@code null} si no hay ninguna válida.
     *
     * @param values fechas en ISO 8601
     * @return la fecha, o {@code null}
     */
    private static Instant latest(List<String> values) {
        return values.stream().map(DatexReader::parseInstant).filter(Objects::nonNull).max(Instant::compareTo)
                .orElse(null);
    }

    /**
     * Concatena dos listas en una nueva.
     *
     * @param a primera lista
     * @param b segunda lista
     * @return una lista con los elementos de las dos, en orden
     */
    private static List<String> concat(List<String> a, List<String> b) {
        var all = new ArrayList<String>(a);
        all.addAll(b);
        return all;
    }
}
