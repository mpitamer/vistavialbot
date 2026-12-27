/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.dgt;

import es.vistavial.adapters.dgt.DatexReader.Batch;
import es.vistavial.adapters.dgt.DatexReader.Row;
import es.vistavial.domain.Direction;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.domain.Roads;
import es.vistavial.domain.Severity;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.xml.stream.XMLStreamException;

/**
 * Incidencias de Cataluña y del País Vasco que la DGT republica en su Punto de Acceso Nacional, en DATEX II
 * 1.0.
 * Son la fuente de respaldo de {@link LiveIncidents}.
 *
 * <p>Las publican el Servei Català de Trànsit ({@code datex2/sct}) y la Dirección de Tráfico del Gobierno
 * Vasco ({@code datex2/dt-gv}), y solo incluyen las situaciones vigentes.
 * Frente a las de la DGT (DATEX II 3.7) tienen tres diferencias que el bot explica al usuario:
 *
 * <ul>
 * <li><b>No publican la gravedad</b>: la categoría (corte, accidente, obras…) sale del tipo de registro y de
 * sus códigos, y el semáforo se basa solo en ella.</li>
 * <li><b>Algunas no publican coordenadas</b>, solo carretera y PK.
 * Se buscan por carretera y PK (favoritos, cámaras de esa carretera) y, si hay cámaras cerca de ese PK, se
 * sitúan junto a ellas (véase {@code TrafficFeeds#locate}).</li>
 * <li><b>El Servei Català de Trànsit no indica el sentido respecto al PK</b>: solo si afecta a los dos
 * sentidos o, si no, el punto cardinal («hacia el norte»), así que las que afectan a uno solo se muestran sin
 * sentido.</li>
 * </ul>
 */
public final class RegionalIncidents {

    /** Incidencias del Servei Català de Trànsit. */
    public static final String SCT_URL = "https://nap.dgt.es/datex2/sct/SituationPublication/all/content.xml";
    /** Incidencias de la Dirección de Tráfico del Gobierno Vasco. */
    public static final String EUSKADI_URL = "https://nap.dgt.es/datex2/dt-gv/SituationPublication/all/content.xml";
    /** Organismo que publica las incidencias de Cataluña. */
    public static final String SCT_SOURCE = "Servei Català de Trànsit";
    /** Organismo que publica las incidencias del País Vasco. */
    public static final String EUSKADI_SOURCE = "Gobierno Vasco";

    /** Campos DATEX II 1.0 que describen la naturaleza de un registro, por orden de especificidad. */
    private static final List<String> DETAIL_FIELDS = List.of("roadOrCarriagewayOrLaneManagementType",
            "trafficRestrictionType", "accidentType", "abnormalTrafficType", "weatherRelatedRoadConditionType",
            "poorEnvironmentType", "environmentalObstructionType", "obstructionType", "vehicleObstructionType",
            "animalPresenceType", "infrastructureDamageType", "nonWeatherRelatedRoadConditionType",
            "winterDrivingManagementType", "constructionWorkType", "roadMaintenanceType", "speedManagementType",
            "networkManagementType", "publicEventType", "disturbanceActivityType", "equipmentOrSystemFaultType");

    /**
     * Código que resume cada tipo de registro ({@code xsi:type}) cuando el registro no trae ningún código
     * propio, como las retenciones del Servei Català de Trànsit ({@code AbnormalTraffic} sin
     * {@code abnormalTrafficType}).
     */
    private static final Map<String, String> RECORD_TYPES = Map.ofEntries(
            Map.entry("abnormaltraffic", "abnormalTraffic"),
            Map.entry("accident", "accident"),
            Map.entry("vehicleobstruction", "vehicleObstruction"),
            Map.entry("animalpresenceobstruction", "animalOnRoad"),
            Map.entry("environmentalobstruction", "environmentalObstruction"),
            Map.entry("generalobstruction", "obstruction"),
            Map.entry("infrastructuredamageobstruction", "infrastructureDamageObstruction"),
            Map.entry("constructionworks", "constructionWork"),
            Map.entry("maintenanceworks", "maintenanceWork"),
            Map.entry("roadworks", "roadworks"),
            Map.entry("weatherrelatedroadconditions", "badWeather"),
            Map.entry("poorenvironmentconditions", "poorEnvironment"),
            Map.entry("activities", "publicEvent"),
            Map.entry("publicevent", "publicEvent"),
            Map.entry("roadorcarriagewayorlanemanagement", "roadOrCarriagewayOrLaneManagement"));

    /** Valores sin información útil para el usuario. */
    private static final Set<String> IGNORED = Set.of("unknown", "other", "Desconocida", "Desconocido");

    /** Provincias del Gobierno Vasco publicadas en mayúsculas o sin la forma oficial. */
    private static final Map<String, String> PROVINCES = Map.of(
            "araba", "Araba/Álava", "alava", "Araba/Álava", "álava", "Araba/Álava", "araba/álava", "Araba/Álava",
            "bizkaia", "Bizkaia", "vizcaya", "Bizkaia", "gipuzkoa", "Gipuzkoa", "guipúzcoa", "Gipuzkoa");

    /** Clase de utilidades: no se instancia. */
    private RegionalIncidents() {
    }

    /**
     * Incidencias vigentes en {@code now} de una publicación DATEX II 1.0 de situaciones: una por cada
     * registro ({@code situationRecord}) vigente.
     * Los registros repetidos en varias situaciones (misma carretera, tramo, sentido y códigos) se cuentan
     * una vez.
     *
     * @param in contenido XML
     * @param now instante con el que se decide la vigencia
     * @param source   organismo que se cita como fuente
     * @param relative la fuente publica de forma fiable el sentido respecto al PK
     * ({@code directionRelative}); el Servei Català de Trànsit pone siempre «ambos»
     * @return las incidencias vigentes y la fecha de publicación
     * @throws XMLStreamException si el documento no es una publicación de situaciones o ninguna se puede
     * interpretar
     */
    public static Batch<Incident> parse(InputStream in, Instant now, String source, boolean relative)
            throws XMLStreamException {
        var batch = DatexReader.read(in, "situation", "situationRecord", "SituationPublication",
                r -> situation(r, now, source, relative));
        var unique = new LinkedHashMap<String, Incident>();
        batch.rows().stream().flatMap(List::stream).forEach(i -> unique.putIfAbsent(duplicateKey(i), i));
        return new Batch<>(List.copyOf(unique.values()), batch.published());
    }

    /**
     * Clave con la que se reconocen los registros repetidos (el Servei Català de Trànsit publica algunas
     * incidencias dos veces, con situaciones distintas): misma carretera, tramo, posición, sentido y códigos.
     * Sin PK ni posición no hay forma de saber si dos registros son la misma incidencia, así que se conservan
     * todos (la clave es su identificador).
     *
     * @param i incidencia
     * @return la clave
     */
    static String duplicateKey(Incident i) {
        if (!Double.isFinite(i.fromPk()) && i.point() == null) {
            return i.id();
        }
        String point = i.point() == null ? ""
                : String.format(Locale.ROOT, "%.4f,%.4f", i.point().lat(), i.point().lon());
        return String.join("|", Roads.key(i.road()), String.valueOf(i.lowPk()), String.valueOf(i.highPk()), point,
                i.direction().name(), String.join(",", i.details()));
    }

    /**
     * Registros vigentes de una situación, como incidencias (lista vacía si ninguno lo está).
     *
     * @param situation fila de la situación, con un registro por subfila
     * @param now instante con el que se decide la vigencia
     * @param source organismo que se cita como fuente
     * @param relative si el sentido relativo al PK de la fuente es fiable
     * @return las incidencias
     */
    static List<Incident> situation(Row situation, Instant now, String source, boolean relative) {
        String id = situation.first("situation@id");
        if (id.isBlank()) {
            throw new IllegalArgumentException("Situación sin identificador");
        }
        List<Row> records = situation.parts().isEmpty() ? List.of(situation) : situation.parts();
        var incidents = new ArrayList<Incident>();
        for (int n = 0; n < records.size(); n++) {
            Row record = records.get(n);
            if (DgtParsers.active(record, now)) {
                Incident incident = incident(id, record, source, relative);
                if (incident != null) {
                    incidents.add(incident);
                }
            }
        }
        return incidents;
    }

    /**
     * Un registro vigente como incidencia, o {@code null} si no indica ni carretera ni posición.
     * Si el registro no trae identificador, se calcula uno con sus datos estables (carretera, PK, posición,
     * sentido, códigos e inicio), que no cambia si la fuente reordena los registros o añade otro a la
     * situación (dos registros idénticos reciben el mismo, y se cuentan una vez).
     *
     * @param situationId identificador de la situación
     * @param record registro
     * @param source organismo que se cita como fuente
     * @param relative si el sentido relativo al PK de la fuente es fiable
     * @return la incidencia, o {@code null}
     */
    private static Incident incident(String situationId, Row record, String source, boolean relative) {
        String road = road(record);
        GeoPoint from = point(record, "from.");
        GeoPoint to = point(record, "to.");
        GeoPoint single = point(record, "");
        GeoPoint point = from != null ? from : single;
        GeoPoint endPoint = from != null ? to : null;
        if (road.isBlank() && point == null) {
            return null;
        }
        // PK en metros: el del punto principal y, en un tramo, el del secundario.
        var pks = record.all("referencePointDistance").stream().map(DatexReader::parseNumber)
                .filter(Double::isFinite).map(m -> m / 1000).toList();
        double lo = pks.stream().mapToDouble(Double::doubleValue).min().orElse(Double.NaN);
        double hi = pks.stream().mapToDouble(Double::doubleValue).max().orElse(Double.NaN);
        var details = details(record);
        Instant start = record.all("overallStartTime").stream().map(DatexReader::parseInstant)
                .filter(Objects::nonNull).min(Instant::compareTo).orElse(null);
        Instant end = record.all("overallEndTime").stream().map(DatexReader::parseInstant)
                .filter(Objects::nonNull).max(Instant::compareTo).orElse(null);
        var comments = new LinkedHashSet<String>();
        comments.addAll(record.all("causeDescription/value"));
        comments.addAll(record.all("generalPublicComment.value"));
        comments.addAll(record.all("comment.value"));
        String recordId = record.first("situationRecord@id");
        Direction direction = direction(record, relative);
        if (recordId.isBlank()) {
            recordId = fallbackId(road, lo, hi, point, direction, details, start);
        }
        return new Incident(situationId + "/" + recordId, road, lo, hi,
                direction, point, descriptor(record, "townName"), province(record),
                DatexVocabulary.classify(details), List.copyOf(details), Severity.UNKNOWN, start, end,
                String.join(" ", comments), source, endPoint);
    }

    /**
     * Identificador de un registro que no lo trae, a partir de sus datos estables: {@code h} y 8 cifras
     * hexadecimales.
     *
     * @param road carretera
     * @param lo PK menor, o {@code NaN}
     * @param hi PK mayor, o {@code NaN}
     * @param point posición, o {@code null}
     * @param direction sentido
     * @param details códigos del registro
     * @param start inicio, o {@code null}
     * @return el identificador
     */
    static String fallbackId(String road, double lo, double hi, GeoPoint point, Direction direction,
            Collection<String> details, Instant start) {
        String place = point == null ? "" : String.format(Locale.ROOT, "%.5f,%.5f", point.lat(), point.lon());
        String key = String.join("|", Roads.key(road), String.valueOf(lo), String.valueOf(hi), place,
                direction.name(), String.join(",", details), String.valueOf(start));
        return "h" + String.format("%08x", key.hashCode());
    }

    /**
     * Códigos del registro.
     * Si la circulación es imposible ({@code impactOnTraffic = impossible}) se añade {@code roadClosed}: así
     * lo publican, por ejemplo, las obras con la calzada cortada y las pruebas deportivas.
     * Si el registro no trae ningún código, se usa el de su tipo.
     *
     * @param record registro
     * @return los códigos, en orden de aparición y sin repetir
     */
    static LinkedHashSet<String> details(Row record) {
        var details = new LinkedHashSet<String>();
        if (record.all("impactOnTraffic").contains("impossible")) {
            details.add("roadClosed");
        }
        for (String field : DETAIL_FIELDS) {
            record.all(field).stream().filter(v -> !IGNORED.contains(v)).forEach(details::add);
        }
        boolean coded = details.stream().anyMatch(d -> !d.equals("roadClosed"));
        if (!coded) {
            String type = DatexReader.localName(record.first("situationRecord@type")).toLowerCase(Locale.ROOT);
            String code = RECORD_TYPES.get(type);
            if (code != null) {
                details.add(code);
            }
        }
        return details;
    }

    /**
     * Carretera del registro: su número o, si no lo indica, el nombre del tramo («linkName»).
     *
     * @param record registro
     * @return la carretera con el formato de la DGT, o cadena vacía
     */
    private static String road(Row record) {
        String road = record.first("roadNumber", "roadName/value");
        if (road.isBlank()) {
            road = descriptor(record, "linkName");
        }
        return RegionalParsers.regionalRoad(road);
    }

    /**
     * Sentido respecto al PK.
     * Un punto cardinal ({@code tpegDirection}, «northBound») indica un solo sentido, pero no cuál respecto
     * al PK: el sentido queda como desconocido en lugar de afirmar que afecta a los dos.
     * Si no, se usa {@code directionRelative} cuando la fuente lo publica de forma fiable y, si no, solo se
     * distingue «ambos sentidos» ({@code bothWays}).
     *
     * @param record registro
     * @param relative si el sentido relativo al PK de la fuente es fiable
     * @return el sentido
     */
    static Direction direction(Row record, boolean relative) {
        var compass = record.all("tpegDirection");
        if (compass.stream().anyMatch(d -> d.endsWith("Bound"))) {
            return Direction.UNKNOWN;
        }
        Direction published = relative ? record.all("directionRelative").stream().map(Direction::parse)
                .filter(d -> d != Direction.UNKNOWN).findFirst().orElse(Direction.UNKNOWN) : Direction.UNKNOWN;
        if (published == Direction.UNKNOWN && compass.contains("bothWays")) {
            return Direction.BOTH;
        }
        return published;
    }

    /**
     * Texto del primer nombre TPEG de la clase indicada («townName», «linkName»), o vacío.
     *
     * @param record registro
     * @param kind clase del nombre
     * @return el texto
     */
    private static String descriptor(Row record, String kind) {
        var values = record.all("descriptor/value");
        var kinds = record.all("tpegDescriptorType");
        for (int i = 0; i < Math.min(values.size(), kinds.size()); i++) {
            if (kinds.get(i).equals(kind)) {
                return values.get(i);
            }
        }
        return "";
    }

    /**
     * Provincia del registro con su nombre oficial, o vacía si se publica como desconocida.
     *
     * @param record registro
     * @return la provincia
     */
    private static String province(Row record) {
        for (String raw : record.all("administrativeArea/value")) {
            if (!IGNORED.contains(raw)) {
                return officialProvince(raw);
            }
        }
        return "";
    }

    /**
     * Nombre oficial de una provincia: «Álava» → «Araba/Álava».
     *
     * @param raw nombre publicado
     * @return el nombre oficial, o el mismo si no tiene otro
     */
    static String officialProvince(String raw) {
        String folded = raw.strip().toLowerCase(Locale.ROOT);
        return ExternalText.label(PROVINCES.getOrDefault(folded, raw.strip()));
    }

    /**
     * Coordenadas dentro del ámbito indicado ({@code ""}, {@code "from."} o {@code "to."}), o {@code null}.
     *
     * @param record registro
     * @param scope prefijo del ámbito
     * @return el punto, o {@code null}
     */
    private static GeoPoint point(Row record, String scope) {
        double lat = record.number(scope + "latitude");
        double lon = record.number(scope + "longitude");
        return Double.isFinite(lat) && Double.isFinite(lon) ? new GeoPoint(lat, lon) : null;
    }
}
