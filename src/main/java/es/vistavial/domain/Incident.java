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
 * @param point        posición representativa (inicio del tramo)
 * @param municipality municipio; puede estar vacío
 * @param province     provincia; puede estar vacía
 * @param type         categoría principal
 * @param details      códigos DATEX II que describen la incidencia (p. ej. {@code roadworks}, {@code laneClosures})
 * @param severity     gravedad publicada
 * @param start        inicio de validez, o {@code null}
 * @param end          fin previsto, o {@code null}
 * @param comment      texto libre publicado por la fuente; puede estar vacío
 * @param source       organismo que publica la incidencia
 */
public record Incident(String id, String road, double fromPk, double toPk, Direction direction, GeoPoint point,
        String municipality, String province, IncidentType type, List<String> details, Severity severity,
        Instant start, Instant end, String comment, String source) implements Located {

    public Incident {
        road = road == null ? "" : road;
        municipality = municipality == null ? "" : municipality;
        province = province == null ? "" : province;
        comment = comment == null ? "" : comment;
        details = List.copyOf(details);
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

    /** Indica si la incidencia afecta a un tramo de {@code roadKey} entre {@code lo} y {@code hi} con un margen. */
    public boolean affects(String roadKey, double lo, double hi, double marginKm) {
        if (!Roads.key(road).equals(roadKey) || !Double.isFinite(fromPk)) {
            return false;
        }
        return lowPk() <= hi + marginKm && highPk() >= lo - marginKm;
    }
}
