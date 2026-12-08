/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.application;

import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Located;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Índice espacial inmutable basado en una rejilla de 0,2° de lado (en España, unos 22 km de norte a sur y unos 17 de
 * este a oeste).
 *
 * <p>Suficiente para unos pocos miles de elementos: una búsqueda solo recorre las celdas que cubren el radio pedido.
 *
 * @param <T> tipo de los elementos, que deben tener posición
 */
public final class GeoGrid<T extends Located> {

    /** Celdas por grado (celdas de 0,2°). */
    private static final double CELLS_PER_DEGREE = 5;
    /** Kilómetros por grado, redondeado a la baja para que la búsqueda nunca se quede corta. */
    private static final double KM_PER_DEGREE = 110;

    /** Elementos de cada celda, por {@link #key(int, int)}. */
    private final Map<Long, List<T>> cells = new HashMap<>();

    /**
     * Indexa los elementos; los que no tienen posición se ignoran.
     *
     * @param items elementos que se indexan
     */
    public GeoGrid(Collection<? extends T> items) {
        for (T item : items) {
            if (item.point() != null) {
                cells.computeIfAbsent(key(cell(item.point().lat()), cell(item.point().lon())), k -> new ArrayList<>())
                        .add(item);
            }
        }
    }

    /**
     * Índice vacío.
     *
     * @param <T> tipo de los elementos
     * @return un índice sin elementos
     */
    public static <T extends Located> GeoGrid<T> empty() {
        return new GeoGrid<>(List.of());
    }

    /**
     * Celda que contiene una latitud o longitud.
     *
     * @param degrees latitud o longitud
     * @return el índice de la celda
     */
    private static int cell(double degrees) {
        return (int) Math.floor(degrees * CELLS_PER_DEGREE);
    }

    /**
     * Clave única de una celda a partir de sus dos índices.
     *
     * @param lat índice de la celda en latitud
     * @param lon índice de la celda en longitud
     * @return la clave
     */
    private static long key(int lat, int lon) {
        return ((long) lat << 32) | (lon & 0xffffffffL);
    }

    /**
     * Elementos a {@code radiusKm} o menos de {@code center}, ordenados por distancia.
     *
     * @param center punto de referencia
     * @param radiusKm radio de búsqueda en kilómetros; debe ser finito (con uno infinito, el recorrido de celdas no
     *                 terminaría)
     * @param filter condición que deben cumplir los elementos
     * @return los elementos encontrados, del más cercano al más lejano
     */
    public List<T> near(GeoPoint center, double radiusKm, Predicate<? super T> filter) {
        double dLat = radiusKm / KM_PER_DEGREE;
        double cos = Math.cos(Math.toRadians(Math.min(89.9, Math.abs(center.lat()) + dLat)));
        double dLon = Math.min(180, dLat / Math.max(0.01, cos));
        // La distancia de cada candidato se calcula una sola vez y se reutiliza para ordenar.
        var found = new ArrayList<Map.Entry<T, Double>>();
        for (int y = cell(center.lat() - dLat); y <= cell(center.lat() + dLat); y++) {
            for (int x = cell(center.lon() - dLon); x <= cell(center.lon() + dLon); x++) {
                for (T item : cells.getOrDefault(key(y, x), List.of())) {
                    if (filter.test(item)) {
                        double distance = center.distanceKm(item.point());
                        if (distance <= radiusKm) {
                            found.add(Map.entry(item, distance));
                        }
                    }
                }
            }
        }
        found.sort(Map.Entry.comparingByValue());
        return found.stream().map(Map.Entry::getKey).toList();
    }

    /**
     * Todos los elementos a {@code radiusKm} o menos de {@code center}, ordenados por distancia.
     *
     * @param center punto de referencia
     * @param radiusKm radio de búsqueda en kilómetros; debe ser finito
     * @return los elementos encontrados, del más cercano al más lejano
     */
    public List<T> near(GeoPoint center, double radiusKm) {
        return near(center, radiusKm, item -> true);
    }
}
