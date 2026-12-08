/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.application;

import es.vistavial.domain.Camera;
import es.vistavial.domain.Direction;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Roads;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Catálogo inmutable de cámaras con índices por identificador, por carretera (ordenado por PK) y espacial.
 */
public final class CameraCatalog {

    /** Orden por PK y, si empatan, por identificador. */
    private static final Comparator<Camera> BY_PK = Comparator.comparingDouble(Camera::pk).thenComparing(Camera::id);

    /** Cámaras por identificador. */
    private final Map<String, Camera> byId = new HashMap<>();
    /** Cámaras por clave de carretera ({@link Roads#key(String)}), ordenadas por PK. */
    private final Map<String, List<Camera>> byRoad;
    /** Índice espacial de las cámaras con posición. */
    private final GeoGrid<Camera> grid;

    /**
     * Construye los índices. Las cámaras con un identificador repetido se ignoran (se conserva la primera).
     *
     * @param cameras cámaras de todas las fuentes
     */
    public CameraCatalog(Collection<Camera> cameras) {
        var roads = new HashMap<String, List<Camera>>();
        for (Camera c : cameras) {
            if (byId.putIfAbsent(c.id(), c) == null) {
                roads.computeIfAbsent(Roads.key(c.road()), k -> new ArrayList<>()).add(c);
            }
        }
        roads.values().forEach(list -> list.sort(BY_PK));
        var sorted = new LinkedHashMap<String, List<Camera>>();
        roads.entrySet().stream()
                .sorted(Map.Entry.comparingByValue(Comparator.comparing(l -> l.getFirst().road(), Roads.NATURAL)))
                .forEach(e -> sorted.put(e.getKey(), List.copyOf(e.getValue())));
        byRoad = Collections.unmodifiableMap(sorted);
        grid = new GeoGrid<>(byId.values());
    }

    /**
     * Catálogo vacío, mientras se descarga el primero.
     *
     * @return un catálogo sin cámaras
     */
    public static CameraCatalog empty() {
        return new CameraCatalog(List.of());
    }

    /**
     * Cámara con el identificador indicado.
     *
     * @param id identificador de la cámara
     * @return la cámara, o vacío si no está en el catálogo
     */
    public Optional<Camera> get(String id) {
        return Optional.ofNullable(byId.get(id));
    }

    /**
     * Todas las cámaras (vista no modificable).
     *
     * @return las cámaras
     */
    public Collection<Camera> all() {
        return Collections.unmodifiableCollection(byId.values());
    }

    /**
     * Número de cámaras.
     *
     * @return el número de cámaras
     */
    public int size() {
        return byId.size();
    }

    /**
     * Cámaras de una carretera ordenadas por PK.
     *
     * @param name nombre de la carretera, en cualquier formato («A-6», «a6»)
     * @return sus cámaras, o una lista vacía
     */
    public List<Camera> road(String name) {
        return byRoad.getOrDefault(Roads.key(name), List.of());
    }

    /**
     * {@code true} si hay cámaras en la carretera (en cualquier formato).
     *
     * @param name nombre de la carretera
     * @return {@code true} si tiene alguna cámara
     */
    public boolean hasRoad(String name) {
        return byRoad.containsKey(Roads.key(name));
    }

    /**
     * Nombres de carretera (tal como los publica la fuente) en orden natural.
     *
     * @return los nombres de las carreteras con cámaras
     */
    public List<String> roadNames() {
        return byRoad.values().stream().map(l -> l.getFirst().road()).toList();
    }

    /**
     * Cámaras con el PK más próximo a {@code pk}; varias si empatan en distancia.
     *
     * @param road nombre de la carretera
     * @param pk punto kilométrico buscado
     * @param direction sentido pedido
     * @return las cámaras más próximas, o una lista vacía si la carretera no tiene cámaras con PK en ese
     * sentido
     */
    public List<Camera> closestByPk(String road, double pk, Direction direction) {
        // Una sola pasada: se guarda la menor distancia y las cámaras que empatan con ella (en orden de PK).
        double best = Double.POSITIVE_INFINITY;
        var closest = new ArrayList<Camera>();
        for (Camera c : road(road)) {
            if (!c.hasPk() || !c.direction().matches(direction)) {
                continue;
            }
            double distance = Math.abs(c.pk() - pk);
            if (distance < best - 1e-6) {
                best = distance;
                closest.clear();
                closest.add(c);
            } else if (Math.abs(distance - best) < 1e-6) {
                closest.add(c);
            }
        }
        return List.copyOf(closest);
    }

    /**
     * Cámaras de una carretera con {@code lo <= PK < hi} en el sentido pedido.
     *
     * @param road nombre de la carretera
     * @param lo PK inicial (incluido)
     * @param hi PK final (excluido)
     * @param direction sentido pedido
     * @return las cámaras del tramo, ordenadas por PK
     */
    public List<Camera> range(String road, double lo, double hi, Direction direction) {
        return road(road).stream()
                .filter(c -> c.hasPk() && c.pk() >= lo && c.pk() < hi && c.direction().matches(direction))
                .toList();
    }

    /**
     * Siguiente cámara de la misma carretera y sentido hacia PK mayores ({@code step > 0}) o menores
     * ({@code step < 0}).
     *
     * @param from cámara de partida
     * @param step dirección del paso: positivo hacia PK mayores, negativo hacia PK menores
     * @return la cámara siguiente, o vacío si no hay más
     */
    public Optional<Camera> step(Camera from, int step) {
        return road(from.road()).stream()
                .filter(c -> c.hasPk() && (c.pk() - from.pk()) * step > 0 && c.direction().matches(from.direction()))
                .min(Comparator.comparingDouble(c -> Math.abs(c.pk() - from.pk())));
    }

    /**
     * Cámara del sentido contrario más próxima en PK, si la fuente distingue sentidos.
     *
     * @param from cámara de partida
     * @return la cámara del otro sentido a 5 km de PK o menos, o vacío si no hay o la fuente no distingue
     * sentidos
     */
    public Optional<Camera> opposite(Camera from) {
        Direction other = from.direction().opposite();
        if (other == from.direction() || !from.hasPk()) {
            return Optional.empty();
        }
        return road(from.road()).stream()
                .filter(c -> c.hasPk() && c.direction() == other && !c.id().equals(from.id()))
                .min(Comparator.comparingDouble(c -> Math.abs(c.pk() - from.pk())))
                .filter(c -> Math.abs(c.pk() - from.pk()) <= 5);
    }

    /**
     * Las {@code count} cámaras más cercanas a un punto, ampliando el radio de búsqueda si es necesario.
     *
     * @param point punto de referencia
     * @param count número de cámaras pedido
     * @param direction sentido pedido
     * @return hasta {@code count} cámaras, de la más cercana a la más lejana
     */
    public List<Camera> closest(GeoPoint point, int count, Direction direction) {
        for (double radius : new double[] {10, 30, 90, 270}) {
            var found = grid.near(point, radius, c -> c.direction().matches(direction));
            if (found.size() >= count) {
                return found.subList(0, count);
            }
        }
        return byId.values().stream()
                .filter(c -> c.direction().matches(direction))
                .sorted(Comparator.comparingDouble(c -> point.distanceKm(c.point())))
                .limit(count)
                .toList();
    }

    /**
     * Cámaras del sentido pedido a {@code radiusKm} o menos de {@code point}, ordenadas por distancia.
     *
     * @param point punto de referencia
     * @param radiusKm radio de búsqueda en kilómetros
     * @param direction sentido pedido
     * @return las cámaras encontradas
     */
    public List<Camera> near(GeoPoint point, double radiusKm, Direction direction) {
        return grid.near(point, radiusKm, c -> c.direction().matches(direction));
    }
}
