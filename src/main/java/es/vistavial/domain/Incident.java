/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.domain;

import java.time.Instant;
import java.util.List;

/**
 * Incidencia de tráfico (una «situación» DATEX II, que puede agrupar varios registros).
 *
 * @param id           identificador de la situación
 * @param road         carretera afectada
 * @param fromPk       PK inicial, o {@code NaN}
 * @param toPk         PK final, o {@code NaN}; igual a {@code fromPk} en incidencias puntuales
 * @param direction    sentido afectado
 * @param point        posición del inicio del tramo (o de la incidencia, si es puntual)
 * @param municipality municipio; puede estar vacío
 * @param province     provincia; puede estar vacía
 * @param type         categoría principal
 * @param details      códigos DATEX II que describen la incidencia (p. ej. {@code roadworks}, {@code laneClosures})
 * @param severity     gravedad publicada
 * @param start        inicio de validez, o {@code null}
 * @param end          fin previsto, o {@code null}
 * @param comment      texto libre publicado por la fuente; puede estar vacío
 * @param source       organismo que publica la incidencia
 * @param endPoint     posición del final del tramo, o {@code null} si la incidencia es puntual o no se publica
 */
public record Incident(String id, String road, double fromPk, double toPk, Direction direction, GeoPoint point,
        String municipality, String province, IncidentType type, List<String> details, Severity severity,
        Instant start, Instant end, String comment, String source, GeoPoint endPoint) implements Located {

    /** Incidencia sin posición final (puntual o de una fuente que no la publica). */
    public Incident(String id, String road, double fromPk, double toPk, Direction direction, GeoPoint point,
            String municipality, String province, IncidentType type, List<String> details, Severity severity,
            Instant start, Instant end, String comment, String source) {
        this(id, road, fromPk, toPk, direction, point, municipality, province, type, details, severity, start, end,
                comment, source, null);
    }

    public Incident {
        road = road == null ? "" : road;
        municipality = municipality == null ? "" : municipality;
        province = province == null ? "" : province;
        comment = comment == null ? "" : comment;
        details = List.copyOf(details);
    }

    /** {@code true} si se conoce el tramo completo: su inicio y su final están en sitios distintos. */
    public boolean isSegment() {
        return point != null && endPoint != null && point.distanceKm(endPoint) > 0.05;
    }

    /**
     * Distancia en kilómetros desde {@code p} hasta la incidencia: hasta el punto más próximo del tramo si se conoce,
     * o hasta su posición si es puntual. Un punto situado a mitad de un corte de 15 km está a 0 km, no a 7,5.
     *
     * @return la distancia, o infinito si la incidencia no tiene posición
     */
    public double distanceKm(GeoPoint p) {
        if (point == null) {
            return Double.POSITIVE_INFINITY;
        }
        return isSegment() ? p.distanceToSegmentKm(point, endPoint) : p.distanceKm(point);
    }

    /** PK menor del tramo afectado. */
    public double lowPk() {
        return Double.isFinite(toPk) ? Math.min(fromPk, toPk) : fromPk;
    }

    /** PK mayor del tramo afectado. */
    public double highPk() {
        return Double.isFinite(toPk) ? Math.max(fromPk, toPk) : fromPk;
    }

    /** Incidencias que justifican un aviso proactivo: cortes, accidentes o gravedad máxima fuera de obras. */
    public boolean severe() {
        return type.critical()
                || severity == Severity.HIGHEST && type != IncidentType.ROADWORKS && type != IncidentType.RESTRICTION;
    }

    /**
     * Nivel de aviso, de 0 (no se avisa) a 3: 3 = corte, 2 = accidente, 1 = otra incidencia de gravedad máxima. Si una
     * incidencia ya avisada sube de nivel (un accidente que acaba en corte total), se vuelve a avisar.
     */
    public int warningLevel() {
        return switch (type) {
            case CLOSURE -> 3;
            case ACCIDENT -> 2;
            default -> severe() ? 1 : 0;
        };
    }

    /** Indica si la incidencia afecta a un tramo de {@code roadKey} entre {@code lo} y {@code hi} con un margen. */
    public boolean affects(String roadKey, double lo, double hi, double marginKm) {
        if (!Roads.key(road).equals(roadKey) || !Double.isFinite(fromPk)) {
            return false;
        }
        return lowPk() <= hi + marginKm && highPk() >= lo - marginKm;
    }
}
