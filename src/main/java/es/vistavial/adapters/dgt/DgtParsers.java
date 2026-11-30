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
import es.vistavial.domain.Severity;
import java.io.InputStream;
import java.time.Instant;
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
     * Incidencias ({@code SituationPublication/datex2_v37.xml}). Cada {@code situation} se convierte en una sola
     * {@link Incident} que reúne los detalles de todos sus registros. Solo se devuelven las vigentes en {@code now}.
     */
    public static Batch<Incident> incidents(InputStream in, Instant now) throws XMLStreamException {
        var batch = DatexReader.read(in, "situation", "SituationPublication", DgtParsers::incident);
        var current = batch.rows().stream()
                .filter(i -> (i.start() == null || !i.start().isAfter(now)) && (i.end() == null || i.end().isAfter(now)))
                .toList();
        return new Batch<>(current, batch.published());
    }

    /**
     * Convierte una {@code situation} en una incidencia. Reúne los detalles de todos sus registros, toma la gravedad
     * máxima y el intervalo de validez más amplio.
     *
     * @return la incidencia, o {@code null} si no tiene identificador o todos sus registros están suspendidos
     */
    static Incident incident(Row r) {
        String id = r.first("situation@id", "situationRecord@id");
        var validity = r.all("validityStatus");
        boolean suspended = !validity.isEmpty() && validity.stream().allMatch("suspended"::equals);
        if (id.isBlank() || suspended) {
            return null;
        }
        var details = new LinkedHashSet<String>();
        for (String field : DETAIL_FIELDS) {
            for (String value : r.all(field)) {
                if (!IGNORED.contains(value)) {
                    details.add(value);
                }
            }
        }
        if (details.isEmpty()) {
            r.all("causeType").stream().filter(v -> !IGNORED.contains(v)).forEach(details::add);
        }
        double from = r.number("from.kilometerPoint", "kilometerPoint");
        double to = r.number("to.kilometerPoint");
        GeoPoint point = point(r, "from.");
        if (point == null) {
            point = point(r, "");
        }
        Severity severity = Severity.UNKNOWN;
        for (String s : r.all("severity")) {
            severity = severity.max(Severity.parse(s));
        }
        for (String s : r.all("overallSeverity")) {
            severity = severity.max(Severity.parse(s));
        }
        Instant start = r.all("overallStartTime").stream().map(DatexReader::parseInstant).filter(Objects::nonNull)
                .min(Instant::compareTo).orElse(null);
        Instant end = r.all("overallEndTime").stream().map(DatexReader::parseInstant).filter(Objects::nonNull)
                .max(Instant::compareTo).orElse(null);
        String comment = String.join(" ", new LinkedHashSet<>(concat(r.all("generalPublicComment.value"),
                r.all("comment.value"))));
        return new Incident(id, r.first("roadName", "roadNumber"), from, Double.isFinite(to) ? to : from,
                Direction.parse(r.first("tpegDirectionRoad", "tpegDirection")), point,
                r.first("from.municipality", "municipality"), r.first("from.province", "province"),
                DatexVocabulary.classify(details), List.copyOf(details), severity, start, end, comment, SOURCE);
    }

    /** Concatena dos listas en una nueva. */
    private static List<String> concat(List<String> a, List<String> b) {
        var all = new java.util.ArrayList<String>(a);
        all.addAll(b);
        return all;
    }
}
