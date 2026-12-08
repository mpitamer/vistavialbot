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
 * @param details      códigos DATEX II que describen la incidencia (p. ej.
 * {@code roadworks}, {@code laneClosures})
 * @param severity     gravedad publicada
 * @param start        inicio de validez, o {@code null}
 * @param end          fin previsto, o {@code null}
 * @param comment      texto libre publicado por la fuente; puede estar vacío
 * @param source       organismo que publica la incidencia
 * @param endPoint     posición del final del tramo, o {@code null} si la incidencia es puntual o no se
 * publica
 */
public record Incident(String id, String road, double fromPk, double toPk, Direction direction, GeoPoint point,
        String municipality, String province, IncidentType type, List<String> details, Severity severity,
        Instant start, Instant end, String comment, String source, GeoPoint endPoint) implements Located {

    /**
     * Incidencia sin posición final (puntual o de una fuente que no la publica).
     *
     * @param id identificador estable de la incidencia
     * @param road carretera; puede estar vacía si la fuente solo publica la posición
     * @param fromPk PK inicial, o {@code NaN} si no se publica
     * @param toPk PK final, o {@code NaN} si no se publica
     * @param direction sentido afectado
     * @param point posición del inicio, o {@code null} si no se publica
     * @param municipality municipio; puede estar vacío
     * @param province provincia; puede estar vacía
     * @param type categoría
     * @param details códigos DATEX II de la causa y del efecto
     * @param severity gravedad publicada
     * @param start inicio, o {@code null} si no se conoce
     * @param end final previsto, o {@code null} si no se conoce
     * @param comment comentario de la fuente; puede estar vacío
     * @param source organismo que la publica
     */
    public Incident(String id, String road, double fromPk, double toPk, Direction direction, GeoPoint point,
            String municipality, String province, IncidentType type, List<String> details, Severity severity,
            Instant start, Instant end, String comment, String source) {
        this(id, road, fromPk, toPk, direction, point, municipality, province, type, details, severity, start, end,
                comment, source, null);
    }

    /** Normaliza los textos opcionales (ausentes como cadena vacía) y copia los códigos en una lista inmutable. */
    public Incident {
        road = road == null ? "" : road;
        municipality = municipality == null ? "" : municipality;
        province = province == null ? "" : province;
        comment = comment == null ? "" : comment;
        details = List.copyOf(details);
    }

    /**
     * {@code true} si se conoce el tramo completo: su inicio y su final distan más de 50 m (por debajo, las
     * dos posiciones son la misma con el redondeo de la fuente y se trata como puntual).
     *
     * @return {@code true} si es un tramo con dos posiciones distintas
     */
    public boolean isSegment() {
        return point != null && endPoint != null && point.distanceKm(endPoint) > 0.05;
    }

    /**
     * Distancia en kilómetros desde {@code p} hasta la incidencia: hasta el punto más próximo del tramo si se
     * conoce, o hasta su posición si es puntual.
     * Un punto situado a mitad de un corte de 15 km está a 0 km, no a 7,5.
     *
     * @param p punto de referencia
     * @return la distancia, o infinito si la incidencia no tiene posición
     */
    public double distanceKm(GeoPoint p) {
        if (point == null) {
            return Double.POSITIVE_INFINITY;
        }
        return isSegment() ? p.distanceToSegmentKm(point, endPoint) : p.distanceKm(point);
    }

    /**
     * PK menor del tramo afectado.
     *
     * @return el PK menor, o {@code NaN} si no se publica
     */
    public double lowPk() {
        return Double.isFinite(toPk) ? Math.min(fromPk, toPk) : fromPk;
    }

    /**
     * PK mayor del tramo afectado.
     *
     * @return el PK mayor, o {@code NaN} si no se publica
     */
    public double highPk() {
        return Double.isFinite(toPk) ? Math.max(fromPk, toPk) : fromPk;
    }

    /**
     * Indica si la incidencia es un accidente, aunque se clasifique como otra categoría de más impacto: un
     * accidente que obliga a cortar la carretera es un {@link IncidentType#CLOSURE}, pero sus códigos siguen
     * diciendo que hubo un accidente ({@code accident}, {@code rearCollision}…).
     *
     * @return {@code true} si es un accidente
     */
    public boolean accident() {
        if (type == IncidentType.ACCIDENT) {
            return true;
        }
        // Se llama con cada incidencia del parte al abrir el menú: se busca sin crear copias en minúsculas.
        for (String code : details) {
            if (containsIgnoringCase(code, "accident") || containsIgnoringCase(code, "collision")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Indica si {@code text} contiene {@code word} sin distinguir mayúsculas ({@code rearCollision} contiene
     * {@code collision}).
     *
     * @param text texto en el que se busca
     * @param word palabra buscada, en minúsculas
     * @return {@code true} si la contiene
     */
    private static boolean containsIgnoringCase(String text, String word) {
        for (int k = 0; k + word.length() <= text.length(); k++) {
            if (text.regionMatches(true, k, word, 0, word.length())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Incidencias que justifican un aviso proactivo: cortes, accidentes o gravedad máxima salvo en obras y
     * restricciones.
     *
     * @return {@code true} si merece un aviso
     */
    public boolean severe() {
        return type.critical()
                || severity == Severity.HIGHEST && type != IncidentType.ROADWORKS && type != IncidentType.RESTRICTION;
    }

    /**
     * Nivel de aviso, de 0 (no se avisa) a 3: 3 = corte, 2 = accidente, 1 = otra incidencia de gravedad
     * máxima.
     * Si una incidencia ya avisada sube de nivel (un accidente que acaba en corte total), se vuelve a avisar.
     *
     * @return el nivel, de 0 a 3
     */
    public int warningLevel() {
        return switch (type) {
            case CLOSURE -> 3;
            case ACCIDENT -> 2;
            default -> severe() ? 1 : 0;
        };
    }

    /**
     * Indica si la incidencia afecta a un tramo de {@code roadKey} entre {@code lo} y {@code hi} con un
     * margen.
     *
     * @param roadKey clave normalizada de la carretera del tramo
     * @param lo PK inicial del tramo
     * @param hi PK final del tramo
     * @param marginKm margen en kilómetros que se añade por cada lado
     * @return {@code true} si la incidencia está en esa carretera y su tramo se solapa con el ampliado
     */
    public boolean affects(String roadKey, double lo, double hi, double marginKm) {
        if (!Double.isFinite(fromPk) || !Roads.key(road).equals(roadKey)) {
            return false;
        }
        return lowPk() <= hi + marginKm && highPk() >= lo - marginKm;
    }
}
