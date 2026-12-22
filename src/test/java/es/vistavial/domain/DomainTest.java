/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Pruebas del modelo de dominio. */
class DomainTest {

    /** Interpreta las formas habituales de escribir carretera, PK y sentido. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "A-6 km 20        | A6   | 20    | ",
            "a6 25            | A6   | 25    | ",
            "AP7 pk 300 decreciente | AP7 | 300 | DOWN",
            "N-I 101,5        | NI   | 101.5 | ",
            "m-30 km 4.2 creciente | M30 | 4.2 | UP",
            "A-62, 25         | A62  | 25    | ",
            "A-6 20 +         | A6   | 20    | UP",
            "cv-35 km 12 ambos | CV35 | 12   | BOTH"})
    void parsesRoadQueries(String text, String road, double pk, Direction direction) {
        var query = RoadQuery.parse(text).orElseThrow();
        assertEquals(road, query.road());
        assertEquals(pk, query.pk(), 1e-9);
        assertEquals(direction, query.direction());
    }

    /** Los textos que no son «carretera + PK» no se interpretan. */
    @Test
    void rejectsTextThatIsNotARoadQuery() {
        assertTrue(RoadQuery.parse("hola").isEmpty());
        assertTrue(RoadQuery.parse("A-6").isEmpty());
        assertTrue(RoadQuery.parse("C-32").isEmpty(), "Una carretera de dos cifras no es «C-3 km 2»");
        assertTrue(RoadQuery.parse("A-62").isEmpty());
        assertTrue(RoadQuery.parse("AP-68").isEmpty());
        assertTrue(RoadQuery.parse("Madrid 20").isEmpty());
        assertTrue(RoadQuery.parse(null).isEmpty());
        assertNull(RoadQuery.parse("A-6 km 20").orElseThrow().direction());
    }

    /** Ordena las carreteras en orden natural, también con números romanos. */
    @Test
    void sortsRoadsNaturally() {
        var roads = new ArrayList<>(List.of("A-10", "N-VI", "A-2", "AP-7", "N-II", "A-1", "N-100", "M-30", "N-I"));
        roads.sort(Roads.NATURAL);
        assertEquals(List.of("A-1", "A-2", "A-10", "AP-7", "M-30", "N-I", "N-II", "N-VI", "N-100"), roads);
        var absurd = new ArrayList<>(List.of("A-99999999999", "A-2"));
        absurd.sort(Roads.NATURAL);
        assertEquals(List.of("A-2", "A-99999999999"), absurd, "Un número enorme no impide ordenar");
    }

    /** Clasifica las carreteras en autopistas, nacionales y otras. */
    @Test
    void groupsRoads() {
        assertEquals(Roads.Group.HIGHWAY, Roads.group("A-6"));
        assertEquals(Roads.Group.HIGHWAY, Roads.group("AP-7"));
        assertEquals(Roads.Group.NATIONAL, Roads.group("N-I"));
        assertEquals(Roads.Group.NATIONAL, Roads.group("N-340"));
        assertEquals(Roads.Group.OTHER, Roads.group("M-30"));
        assertEquals(Roads.Group.OTHER, Roads.group("CV-35"));
    }

    /** Convierte los nombres en mayúsculas a un formato fácil de leer. */
    @Test
    void formatsNamesForReading() {
        assertEquals("Las Palmas", Roads.titleCase("LAS PALMAS"));
        assertEquals("Santa Cruz de Tenerife", Roads.titleCase("SANTA CRUZ DE TENERIFE"));
        assertEquals("Montcada i Reixac", Roads.titleCase("Montcada i Reixac"));
        assertEquals("a coruna", Roads.fold("A Coruña"));
        assertEquals(6, Roads.roman("VI"));
        assertEquals(4, Roads.roman("IV"));
    }

    /** Coincidencia e inversión de sentidos. */
    @Test
    void directionsMatchAndInvert() {
        assertTrue(Direction.UP.matches(Direction.BOTH));
        assertTrue(Direction.BOTH.matches(Direction.DOWN));
        assertFalse(Direction.UP.matches(Direction.DOWN));
        assertTrue(Direction.UNKNOWN.matches(Direction.UP), "Sin sentido publicado: puede enfocar cualquiera");
        assertFalse(Direction.DOWN.matches(Direction.UP));
        assertEquals(Direction.DOWN, Direction.UP.opposite());
        assertEquals(Direction.UP, Direction.parse("positive"));
        assertEquals(Direction.DOWN, Direction.parse("Decreciente"));
        assertEquals(Direction.UNKNOWN, Direction.parse(null));
    }

    /** Calcula distancias y rechaza coordenadas fuera de rango. */
    @Test
    void measuresDistances() {
        var madrid = new GeoPoint(40.4168, -3.7038);
        var toledo = new GeoPoint(39.8628, -4.0273);
        assertEquals(67, madrid.distanceKm(toledo), 2);
        assertThrows(IllegalArgumentException.class, () -> new GeoPoint(91, 0));
        assertThrows(IllegalArgumentException.class, () -> new GeoPoint(Double.NaN, 0));
    }

    /** Un punto a mitad de un tramo está a 0 km de la incidencia, aunque esté lejos de su inicio. */
    @Test
    void measuresDistanceToTheWholeSection() {
        var start = new GeoPoint(40.50, -3.80);
        var end = new GeoPoint(40.62, -3.80); // Unos 13 km hacia el norte.
        var middle = new GeoPoint(40.56, -3.80);
        var cut = new Incident("1", "A-6", 20, 33, Direction.UP, start, "", "", IncidentType.CLOSURE, List.of(),
                es.vistavial.domain.Severity.HIGHEST, null, null, "", "DGT", end);
        assertTrue(cut.isSegment());
        assertEquals(0, cut.distanceKm(middle), 0.01, "A mitad del tramo");
        assertEquals(6.7, middle.distanceKm(start), 0.1, "Mientras que el inicio está a casi 7 km");
        assertEquals(1, cut.distanceKm(new GeoPoint(40.56, -3.8118)), 0.05, "1 km al oeste del tramo");
        assertEquals(3, cut.warningLevel(), "Un corte tiene el nivel de aviso máximo");
    }

    /** Una incidencia conoce el tramo al que afecta y si es grave. */
    @Test
    void incidentsKnowTheSectionTheyAffect() {
        var incident = new Incident("1", "A-6", 14, 12, Direction.UP, new GeoPoint(40.5, -3.9), "", "Madrid",
                IncidentType.CLOSURE, List.of("roadClosed"), Severity.HIGHEST, null, null, "", "DGT");
        assertEquals(12, incident.lowPk());
        assertEquals(14, incident.highPk());
        assertTrue(incident.affects("A6", 10, 12.5, 0));
        assertTrue(incident.affects("A6", 16, 16, 5));
        assertFalse(incident.affects("A6", 20, 30, 0));
        assertFalse(incident.affects("A62", 10, 13, 0));
        assertTrue(incident.severe());
    }

}
