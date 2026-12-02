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
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import javax.xml.stream.XMLStreamException;

/** Interpretación de las publicaciones DATEX II 3.7 del Punto de Acceso Nacional de la DGT. */
public final class DgtParsers {

    /** Organismo que se cita como fuente de los datos. */
    public static final String SOURCE = "DGT";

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

    /** Coordenadas de la fila dentro del ámbito indicado ({@code ""} o {@code "from."}), o {@code null} si faltan. */
    private static GeoPoint point(Row r, String scope) {
        double lat = r.number(scope + "latitude");
        double lon = r.number(scope + "longitude");
        return Double.isFinite(lat) && Double.isFinite(lon) ? new GeoPoint(lat, lon) : null;
    }

    /** Publicación de cámaras ({@code DevicePublication/camaras_datex2_v37.xml}). */
    public static Batch<Camera> cameras(InputStream in) throws XMLStreamException {
        return DatexReader.read(in, "device", "DevicePublication", r -> {
            String id = r.first("device@id");
            String url = r.first("deviceUrl");
            String road = r.first("roadName");
            GeoPoint point = point(r, "");
            if (!r.first("typeOfDevice").equalsIgnoreCase("camera") || id.isBlank() || road.isBlank()
                    || !url.startsWith("http") || point == null) {
                return null;
            }
            return new Camera(id, road, r.number("kilometerPoint"),
                    Direction.parse(r.first("tpegDirectionRoad", "tpegDirection")), point,
                    r.first("roadDestination"), r.first("province"), url, SOURCE);
        });
    }

    /** Ubicación de los paneles de mensaje variable ({@code DevicePublication/vms_datex2_v37.xml}). */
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

    /** Mensaje activo de un panel. */
    public record PanelText(String id, String text) {
    }

    /** Mensajes activos de los paneles ({@code VmsPublication/datex2_v37.xml}); los paneles apagados se omiten. */
    public static Batch<PanelText> panelMessages(InputStream in) throws XMLStreamException {
        return DatexReader.read(in, "vmsControllerStatus", "VmsPublication", r -> {
            String id = r.first("vmsControllerReference@id");
            String text = r.all("textLine").stream()
                    .map(line -> line.replaceAll("\\s+", " ").strip())
                    .filter(line -> !line.isEmpty())
                    .distinct()
                    .collect(Collectors.joining(" · "));
            return new PanelText(id, text);
        });
    }

    /**
     * Resultado de interpretar una {@code situation}.
     *
     * @param incidents incidencias vigentes (una por carretera afectada); vacía si la situación está suspendida, aún
     *                  no ha empezado o ya terminó
     * @param valid     la situación tiene identificador y se pudo interpretar; distingue «sin incidencias vigentes»
     *                  (un parte válido) de «documento ilegible» (un error)
     */
    record Situation(List<Incident> incidents, boolean valid) {
    }

    /**
     * Incidencias ({@code SituationPublication/datex2_v37.xml}) vigentes en {@code now}.
     *
     * <p>La vigencia se decide <b>registro a registro</b> ({@code situationRecord}): una situación puede reunir un
     * registro ya terminado y otro abierto, y solo los vigentes cuentan para el tramo, los detalles, la gravedad y el
     * horario. Un parte en el que ninguna situación está vigente es válido y devuelve una lista vacía.
     *
     * @throws XMLStreamException si el documento no es una publicación de situaciones o ninguna situación se puede
     *                            interpretar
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

    /**
     * Convierte una {@code situation} en incidencias a partir de sus registros vigentes. Los registros vigentes de una
     * misma carretera se reúnen en una sola incidencia (detalles de todos, gravedad máxima, horario más amplio); si la
     * situación afecta a varias carreteras, se crea una incidencia por carretera.
     */
    static Situation situation(Row r, Instant now) {
        String id = r.first("situation@id", "situationRecord@id");
        if (id.isBlank()) {
            return new Situation(List.of(), false);
        }
        List<Row> records = r.parts().isEmpty() ? List.of(r) : r.parts();
        var byRoad = new LinkedHashMap<String, List<Row>>();
        for (Row record : records) {
            if (active(record, now)) {
                byRoad.computeIfAbsent(Roads.key(road(record, r)), k -> new ArrayList<>())
                        .add(record);
            }
        }
        var incidents = new ArrayList<Incident>();
        for (var group : byRoad.entrySet()) {
            String incidentId = byRoad.size() == 1 ? id : id + ":" + group.getKey();
            incidents.add(incident(incidentId, group.getValue(), r));
        }
        return new Situation(List.copyOf(incidents), true);
    }

    /**
     * Indica si un registro está vigente en {@code now}: no está suspendido, ya empezó y no ha terminado. Un registro
     * sin fecha de fin sigue vigente.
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

    /** Carretera de un registro o, si no la indica, la de la situación. */
    private static String road(Row record, Row situation) {
        String road = record.first("roadName", "roadNumber");
        return road.isBlank() ? situation.first("roadName", "roadNumber") : road;
    }

    /**
     * Reúne en una incidencia los registros vigentes de una misma carretera. La ubicación (PK, coordenadas, municipio,
     * sentido) es la del primer registro; los detalles, la gravedad y el comentario, los de todos.
     *
     * @param id        identificador de la incidencia
     * @param records   registros vigentes, al menos uno
     * @param situation la situación completa, para los datos comunes que no estén en los registros
     */
    private static Incident incident(String id, List<Row> records, Row situation) {
        Row first = records.getFirst();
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
        double from = first.number("from.kilometerPoint", "kilometerPoint");
        double to = first.number("to.kilometerPoint");
        GeoPoint point = point(first, "from.");
        if (point == null) {
            point = point(first, "");
        }
        GeoPoint endPoint = point(first, "to."); // Final del tramo; null en las incidencias puntuales.
        Severity severity = Severity.UNKNOWN;
        for (Row record : records) {
            for (String s : record.all("severity")) {
                severity = severity.max(Severity.parse(s));
            }
        }
        for (String s : situation.all("overallSeverity")) {
            severity = severity.max(Severity.parse(s));
        }
        Instant start = records.stream().map(rec -> earliest(rec.all("overallStartTime"))).filter(Objects::nonNull)
                .min(Instant::compareTo).orElse(null);
        // Si algún registro vigente no tiene fin, la incidencia tampoco lo tiene.
        boolean open = records.stream().anyMatch(rec -> latest(rec.all("overallEndTime")) == null);
        Instant end = open ? null : records.stream().map(rec -> latest(rec.all("overallEndTime")))
                .max(Instant::compareTo).orElse(null);
        var comments = new LinkedHashSet<String>();
        records.forEach(rec -> comments.addAll(concat(rec.all("generalPublicComment.value"), rec.all("comment.value"))));
        return new Incident(id, road(first, situation), from, Double.isFinite(to) ? to : from,
                Direction.parse(first.first("tpegDirectionRoad", "tpegDirection")), point,
                first.first("from.municipality", "municipality"), first.first("from.province", "province"),
                DatexVocabulary.classify(details), List.copyOf(details), severity, start, end,
                String.join(" ", comments), SOURCE, endPoint);
    }

    /** La fecha más temprana de la lista, o {@code null} si no hay ninguna válida. */
    private static Instant earliest(List<String> values) {
        return values.stream().map(DatexReader::parseInstant).filter(Objects::nonNull).min(Instant::compareTo)
                .orElse(null);
    }

    /** La fecha más tardía de la lista, o {@code null} si no hay ninguna válida. */
    private static Instant latest(List<String> values) {
        return values.stream().map(DatexReader::parseInstant).filter(Objects::nonNull).max(Instant::compareTo)
                .orElse(null);
    }

    /** Concatena dos listas en una nueva. */
    private static List<String> concat(List<String> a, List<String> b) {
        var all = new ArrayList<String>(a);
        all.addAll(b);
        return all;
    }
}
