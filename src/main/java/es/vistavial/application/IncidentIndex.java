/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.application;

import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.domain.Roads;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Instantánea inmutable de un parte de incidencias: la lista, su fecha de publicación y los índices para buscarlas.
 * Se publica de una vez, de modo que una consulta nunca combina la lista de un parte con el índice o la fecha de otro.
 *
 * <p>Índices:
 * <ul>
 *   <li>Por posición de inicio, en una {@link GeoGrid}: todas las que tienen posición. Basta para las puntuales.</li>
 *   <li>Por tramo: las incidencias que ocupan un tramo (un corte de 15 km, unas obras largas) se comprueban por su
 *       distancia al tramo, de modo que un punto a mitad del tramo las encuentra aunque esté lejos de su inicio. Cada
 *       tramo guarda su rectángulo envolvente para descartar enseguida los lejanos.</li>
 *   <li>Por carretera, para buscar las de una carretera sin recorrer todo el parte.</li>
 * </ul>
 */
public final class IncidentIndex {

    /** Kilómetros por grado de latitud, redondeado a la baja para que el descarte nunca sea excesivo. */
    private static final double KM_PER_DEGREE = 110;

    /** Todas las incidencias del parte. */
    private final List<Incident> all;
    /** Fecha de publicación del parte, o {@code null} si aún no hay ninguno. */
    private final Instant published;
    /** Índice por posición de inicio. */
    private final GeoGrid<Incident> grid;
    /** Incidencias con tramo conocido, que se comprueban por su distancia al tramo. */
    private final List<Incident> segments;
    /** Rectángulo envolvente de cada tramo de {@link #segments}: latitud y longitud mínimas y máximas. */
    private final double[][] boxes;
    /** Incidencias por clave de carretera. */
    private final Map<String, List<Incident>> byRoad = new HashMap<>();

    /**
     * Indexa las incidencias sin fecha de publicación (pruebas y fuentes que no la publican).
     *
     * @param incidents incidencias que se indexan
     */
    public IncidentIndex(Collection<Incident> incidents) {
        this(incidents, null);
    }

    /**
     * Indexa un parte.
     *
     * @param incidents incidencias; las que no tienen posición solo se indexan por carretera
     * @param published fecha de publicación del parte, o {@code null}
     */
    public IncidentIndex(Collection<Incident> incidents, Instant published) {
        this.all = List.copyOf(incidents);
        this.published = published;
        this.grid = new GeoGrid<>(incidents);
        this.segments = incidents.stream().filter(Incident::isSegment).toList();
        this.boxes = segments.stream().map(i -> new double[] {Math.min(i.point().lat(), i.endPoint().lat()),
                Math.max(i.point().lat(), i.endPoint().lat()), Math.min(i.point().lon(), i.endPoint().lon()),
                Math.max(i.point().lon(), i.endPoint().lon())}).toArray(double[][]::new);
        for (Incident i : incidents) {
            byRoad.computeIfAbsent(Roads.key(i.road()), k -> new ArrayList<>()).add(i);
        }
        byRoad.replaceAll((k, v) -> List.copyOf(v));
    }

    /**
     * Índice vacío, mientras se descarga el primer parte.
     *
     * @return un índice sin incidencias
     */
    public static IncidentIndex empty() {
        return new IncidentIndex(List.of());
    }

    /**
     * Todas las incidencias del parte.
     *
     * @return la lista inmutable de incidencias
     */
    public List<Incident> all() {
        return all;
    }

    /**
     * Fecha de publicación del parte, o {@code null}.
     *
     * @return la fecha, o {@code null}
     */
    public Instant published() {
        return published;
    }

    /**
     * Incidencias de una carretera (clave de {@link Roads#key(String)}).
     *
     * @param roadKey clave normalizada de la carretera
     * @return sus incidencias, en el orden del parte
     */
    public List<Incident> onRoad(String roadKey) {
        return byRoad.getOrDefault(roadKey, List.of());
    }

    /**
     * Incidencias a {@code radiusKm} o menos de {@code point}, medidos hasta su tramo si lo tienen, ordenadas de más a
     * menos cercana.
     *
     * @param point punto de referencia
     * @param radiusKm radio de búsqueda en kilómetros
     * @return las incidencias encontradas
     */
    public List<Incident> near(GeoPoint point, double radiusKm) {
        var found = new LinkedHashSet<Incident>();
        for (Incident i : grid.near(point, radiusKm)) {
            if (i.distanceKm(point) <= radiusKm) {
                found.add(i);
            }
        }
        double dLat = radiusKm / KM_PER_DEGREE;
        double dLon = dLat / Math.max(0.01, Math.cos(Math.toRadians(Math.min(89.9, Math.abs(point.lat()) + dLat))));
        for (int k = 0; k < segments.size(); k++) {
            double[] box = boxes[k];
            if (point.lat() < box[0] - dLat || point.lat() > box[1] + dLat
                    || point.lon() < box[2] - dLon || point.lon() > box[3] + dLon) {
                continue; // Fuera del rectángulo ampliado: no puede estar a menos de radiusKm.
            }
            Incident i = segments.get(k);
            if (i.distanceKm(point) <= radiusKm) {
                found.add(i);
            }
        }
        var distance = new HashMap<Incident, Double>();
        found.forEach(i -> distance.put(i, i.distanceKm(point)));
        return found.stream().sorted(Comparator.comparingDouble(distance::get)).toList();
    }
}
