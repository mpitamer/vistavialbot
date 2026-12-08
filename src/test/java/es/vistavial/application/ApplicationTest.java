/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.application;

import static es.vistavial.TestData.camera;
import static es.vistavial.TestData.incident;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import es.vistavial.domain.Camera;
import es.vistavial.domain.Direction;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.IncidentType;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Pruebas de los casos de uso: catálogo, índice espacial, rutas y detector de movimiento. */
class ApplicationTest {

    private final CameraCatalog catalog = new CameraCatalog(List.of(
            camera("a", 10, Direction.UP), camera("b", 20, Direction.UP), camera("c", 30, Direction.UP),
            camera("d", 20.2, Direction.DOWN), camera("e", 45, Direction.BOTH), camera("a", 99, Direction.UP)));

    /** Indexa por carretera y descarta identificadores repetidos. */
    @Test
    void indexesByRoadAndIgnoresDuplicates() {
        assertEquals(5, catalog.size());
        assertEquals(List.of("a", "b", "d", "c", "e"), catalog.road("a 6").stream().map(Camera::id).toList());
        assertTrue(catalog.hasRoad("A6"));
        assertEquals(List.of("A-6"), catalog.roadNames());
    }

    /** Encuentra la cámara más próxima a un PK en cada sentido. */
    @Test
    void findsClosestCameraByKilometrePoint() {
        assertEquals("b", catalog.closestByPk("A-6", 21, Direction.UP).getFirst().id());
        assertEquals("d", catalog.closestByPk("A-6", 21, Direction.DOWN).getFirst().id());
        assertEquals(List.of("b"), catalog.closestByPk("A-6", 19, Direction.BOTH).stream().map(Camera::id).toList());
        assertTrue(catalog.closestByPk("N-1", 1, Direction.BOTH).isEmpty());
    }

    /** La cámara anterior y siguiente son del mismo sentido; el sentido contrario, la más próxima. */
    @Test
    void navigatesWithinTheSameDirection() {
        Camera b = catalog.get("b").orElseThrow();
        assertEquals("c", catalog.step(b, 1).orElseThrow().id());
        assertEquals("a", catalog.step(b, -1).orElseThrow().id());
        assertTrue(catalog.step(catalog.get("a").orElseThrow(), -1).isEmpty());
        assertEquals("d", catalog.opposite(b).orElseThrow().id());
        assertTrue(catalog.opposite(catalog.get("e").orElseThrow()).isEmpty(), "BOTH no tiene sentido contrario");
    }

    /** Filtra por tramo y sentido y encuentra las cámaras más cercanas. */
    @Test
    void filtersRangesAndNearestCameras() {
        assertEquals(List.of("b", "d"), catalog.range("A6", 0, 50, Direction.BOTH).stream()
                .filter(c -> c.pk() >= 20 && c.pk() < 25).map(Camera::id).toList());
        assertEquals(List.of("a", "b", "c", "e"), catalog.range("A6", 0, 50, Direction.UP).stream()
                .map(Camera::id).toList());
        var origin = catalog.get("a").orElseThrow().point();
        assertEquals(List.of("a", "b"), catalog.closest(origin, 2, Direction.UP).stream().map(Camera::id).toList());
        assertEquals(5, catalog.closest(origin, 20, Direction.BOTH).size());
    }

    /** El índice espacial devuelve lo que está dentro del radio, por distancia. */
    @Test
    void gridFindsItemsWithinRadiusOrderedByDistance() {
        var grid = new GeoGrid<>(catalog.all());
        var found = grid.near(new GeoPoint(40.42, -3.70), 15);
        assertEquals("a", found.getFirst().id());
        assertTrue(found.stream().allMatch(c -> new GeoPoint(40.42, -3.70).distanceKm(c.point()) <= 15));
    }

    /** La ruta solo incluye lo que está cerca del recorrido. */
    @Test
    void corridorKeepsOnlyCamerasAlongTheRoute() {
        var route = Corridor.parse("40.42,-3.70 / 40.70,-3.98", 5);
        var along = route.filter(catalog.all());
        assertEquals(List.of("a", "b", "d", "c", "e"), along.stream().map(Camera::id).toList());
        assertFalse(route.contains(new GeoPoint(41.5, -2.0)));
        assertEquals(39, route.lengthKm(), 2);
    }

    /** Detecta el movimiento con la ubicación en directo y gestiona la confirmación del modo acompañante. */
    @Test
    void detectsMovementFromLiveLocation() {
        var guard = new MotionGuard();
        long t = 1_000_000;
        guard.update(7, 1, new GeoPoint(40.0, -3.0), t, t, 3600);
        assertFalse(guard.isMoving(7, t + 1));
        guard.update(7, 1, new GeoPoint(40.003, -3.0), t, t + 10, 3600); // ~330 m en 10 s ≈ 120 km/h
        assertTrue(guard.isMoving(7, t + 11));
        guard.update(7, 1, new GeoPoint(40.003, -3.0), t, t + 60, 3600); // detenido
        assertFalse(guard.isMoving(7, t + 61));
        guard.update(7, 1, new GeoPoint(40.006, -3.0), t, t + 70, 3600);
        assertTrue(guard.isMoving(7, t + 71));
        assertFalse(guard.isMoving(7, t + 3601), "La protección caduca con la ubicación en directo");
        assertFalse(guard.isMoving(8, t), "Usuario sin ubicación en directo");

        guard.update(9, 1, new GeoPoint(40.0, -3.0), t, t, 3600);
        guard.update(9, 1, new GeoPoint(40.003, -3.0), t, t + 10, 3600);
        assertTrue(guard.needsConsent(9, t + 11));
        guard.confirmPassenger(9);
        assertFalse(guard.needsConsent(9, t + 11), "Acompañante confirmado");
        guard.update(9, 1, new GeoPoint(40.006, -3.0), t, t + 20, 3600);
        assertTrue(guard.isPassenger(9, t + 21), "Se mantiene en la misma ubicación en directo");
        guard.update(9, 2, new GeoPoint(40.0, -3.0), t + 30, t + 30, 3600);
        guard.update(9, 2, new GeoPoint(40.003, -3.0), t + 30, t + 40, 3600);
        assertTrue(guard.needsConsent(9, t + 41), "Una nueva ubicación en directo vuelve a preguntar");
    }

    /** El índice encuentra un tramo largo desde un punto intermedio y descarta lo que está lejos. */
    @Test
    void indexFindsLongSectionsFromAnyPointAlongThem() {
        var start = new GeoPoint(40.50, -3.80);
        var end = new GeoPoint(40.62, -3.80);
        var section = new es.vistavial.domain.Incident("s", "A-6", 20, 33, Direction.UP, start, "", "",
                IncidentType.CLOSURE, List.of(), es.vistavial.domain.Severity.HIGHEST, null, null, "", "DGT", end);
        var point = incident("p", "A-6", 20, 20, IncidentType.ROADWORKS, start);
        var index = new IncidentIndex(List.of(section, point));
        assertEquals(List.of("s"), index.near(new GeoPoint(40.58, -3.80), 5).stream()
                .map(es.vistavial.domain.Incident::id).toList(), "Solo el tramo, no la obra puntual de su inicio");
        assertEquals(List.of("s", "p"), index.near(start, 1).stream().map(es.vistavial.domain.Incident::id).toList());
        assertTrue(index.near(new GeoPoint(41.5, -3.8), 5).isEmpty());
        assertEquals(2, index.onRoad("A6").size(), "Índice por carretera");
        assertTrue(index.onRoad("A1").isEmpty());
    }

    /**
     * La ruta incluye un corte que la cruza aunque sus dos extremos queden fuera de la franja, y uno paralelo
     * dentro del margen; descarta uno paralelo lejano.
     */
    @Test
    void routesIncludeSectionsThatCrossThem() {
        // Ruta de oeste a este a lo largo del paralelo 40,5 (unos 85 km), con 5 km de margen.
        var route = new Corridor(new GeoPoint(40.5, -4.0), new GeoPoint(40.5, -3.0), 5);
        var crossing = section("cross", new GeoPoint(40.3, -3.5), new GeoPoint(40.7, -3.5)); // Norte-sur, 22 km a cada lado.
        var near = section("near", new GeoPoint(40.53, -3.8), new GeoPoint(40.53, -3.6)); // Paralelo a unos 3 km.
        var far = section("far", new GeoPoint(40.7, -3.8), new GeoPoint(40.7, -3.6)); // Paralelo a unos 22 km.
        assertEquals(List.of("near", "cross"), route.incidents(List.of(crossing, near, far)).stream()
                .map(es.vistavial.domain.Incident::id).toList(), "Ordenadas del origen al destino");
        assertFalse(route.contains(crossing.point()), "El inicio del corte está fuera de la franja");
    }

    /**
     * Un tramo alcanza la ruta si la cruza en cualquier punto (también en diagonal y lejos del centro) o se
     * acerca a menos del margen; cruzar la prolongación de la ruta, antes del origen o después del destino,
     * no cuenta.
     */
    @Test
    void sectionsReachTheRouteOnlyWhereItRuns() {
        var route = new Corridor(new GeoPoint(40.5, -4.0), new GeoPoint(40.5, -3.0), 1);
        assertTrue(route.reaches(new GeoPoint(40.3, -3.85), new GeoPoint(40.7, -3.65)), "Cruce en diagonal");
        assertFalse(route.reaches(new GeoPoint(40.3, -2.7), new GeoPoint(40.7, -2.7)), "Después del destino");
        assertFalse(route.reaches(new GeoPoint(40.3, -4.3), new GeoPoint(40.7, -4.3)), "Antes del origen");
        // Tramo en diagonal que no cruza: su extremo más cercano queda a unos 2,2 km de la ruta.
        var a = new GeoPoint(40.52, -3.9);
        var b = new GeoPoint(40.9, -3.1);
        assertFalse(route.reaches(a, b), "A más del margen de 1 km");
        assertTrue(new Corridor(route.origin(), route.destination(), 3).reaches(a, b), "Dentro de un margen de 3 km");
    }

    /**
     * El avance se mide sobre el plano proyectado: en una ruta en diagonal, un punto de la esquina avanza
     * según la proporción real entre grados de longitud y de latitud a esa altura.
     */
    @Test
    void measuresProgressAlongTheRoute() {
        var route = new Corridor(new GeoPoint(40.0, -4.0), new GeoPoint(41.0, -3.0), 5);
        // cos(40,5°) ≈ 0,7604: dx ≈ 84,6 km, dy ≈ 111,2 km; la esquina (40, -3) avanza dx² / (dx² + dy²).
        assertEquals(0.366, route.progress(new GeoPoint(40.0, -3.0)), 0.005);
        assertEquals(0.5, route.progress(new GeoPoint(40.5, -3.5)), 0.005);
        assertEquals(0, route.progress(new GeoPoint(39.0, -5.0)), "Antes del origen, 0");
        assertEquals(1, route.progress(new GeoPoint(42.0, -2.0)), "Después del destino, 1");
    }

    /** Incidencia de prueba que ocupa el tramo {@code a}–{@code b}. */
    private static es.vistavial.domain.Incident section(String id, GeoPoint a, GeoPoint b) {
        return new es.vistavial.domain.Incident(id, "M-1", 0, 10, Direction.UP, a, "", "", IncidentType.CLOSURE,
                List.of(), es.vistavial.domain.Severity.HIGHEST, null, null, "", "DGT", b);
    }

    /** El semáforo resume las incidencias y la antigüedad del parte. */
    @Test
    void summarisesTrafficLevel() {
        var now = Instant.parse("2026-11-30T12:00:00Z");
        var p = new GeoPoint(40.5, -3.8);
        assertEquals(TrafficLevel.NO_DATA, TrafficLevel.of(List.of(), null, now));
        assertEquals(TrafficLevel.STALE, TrafficLevel.of(List.of(), now.minus(Duration.ofHours(1)), now));
        assertEquals(TrafficLevel.CLEAR, TrafficLevel.of(List.of(), now, now));
        assertEquals(TrafficLevel.CLOSURE,
                TrafficLevel.of(List.of(incident("1", "A-6", 1, 2, IncidentType.CLOSURE, p)), now, now));
        assertEquals(TrafficLevel.SEVERE,
                TrafficLevel.of(List.of(incident("1", "A-6", 1, 2, IncidentType.ACCIDENT, p)), now, now));
    }
}
