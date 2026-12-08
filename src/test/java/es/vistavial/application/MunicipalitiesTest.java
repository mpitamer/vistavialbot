/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import es.vistavial.domain.Municipality;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Búsqueda de municipios por su nombre en la lista incluida en el programa. */
class MunicipalitiesTest {

    private final Municipalities all = Municipalities.spain();

    private List<String> labels(String text) {
        return all.search(text).stream().map(Municipality::label).toList();
    }

    /** La lista tiene todos los municipios de la relación del INE, cada uno con su posición dentro de España. */
    @Test
    void includesEveryMunicipalityInSpain() {
        assertEquals(8132, all.size());
        var getafe = all.get("28065").orElseThrow();
        assertEquals("Getafe (Madrid)", getafe.label());
        assertEquals(40.3, getafe.point().lat(), 0.05);
        assertEquals(-3.72, getafe.point().lon(), 0.05);
        assertEquals("Madrid", all.get("28079").orElseThrow().label(), "Sin repetir la provincia");
    }

    /**
     * Sin distinguir mayúsculas, tildes, guiones ni apóstrofos, con el artículo opcional y en cualquiera de
     * las lenguas oficiales.
     */
    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
        "getafe; Getafe (Madrid)",
        "GETAFE ; Getafe (Madrid)",
        "Donostia; Donostia/San Sebastián (Gipuzkoa)",
        "san sebastian; Donostia/San Sebastián (Gipuzkoa)",
        "La Coruña; A Coruña",
        "coruna; A Coruña",
        "Vitoria; Vitoria-Gasteiz (Álava)",
        "gasteiz; Vitoria-Gasteiz (Álava)",
        "Hospitalet de Llobregat; L'Hospitalet de Llobregat (Barcelona)",
        "l'hospitalet de llobregat; L'Hospitalet de Llobregat (Barcelona)",
        "Gerona; Girona",
        "Palma de Mallorca; Palma (Illes Balears)",
        "las rozas de madrid; Las Rozas de Madrid (Madrid)",
        "Rozas de Madrid; Las Rozas de Madrid (Madrid)",
    })
    void findsMunicipalitiesByAnyOfTheirNames(String text, String expected) {
        assertEquals(List.of(expected), labels(text));
    }

    /** Si varios se llaman igual se ofrecen todos, el más poblado primero. */
    @Test
    void listsMunicipalitiesWithTheSameNameByPopulation() {
        assertEquals(List.of("Mieres (Asturias)", "Mieres (Girona)"), labels("Mieres"));
    }

    /** Basta con el principio del nombre (3 letras o más); un nombre exacto tiene prioridad. */
    @Test
    void completesTheBeginningOfTheName() {
        var alcala = labels("alcala");
        assertTrue(alcala.size() > 5, alcala.toString());
        assertEquals("Alcalá de Henares (Madrid)", alcala.getFirst(), "El más poblado primero");
        assertEquals(List.of("Getafe (Madrid)"), labels("getaf"));
        assertEquals(List.of("Ea (Bizkaia)"), labels("Ea"), "Un nombre de 2 letras, solo exacto");
        assertEquals(List.of("Ávila"), labels("avila"), "Exacto, no también «Avilés»");
    }

    /** Lo que no es ningún municipio no encuentra nada. */
    @ParameterizedTest
    @CsvSource({"xyzzy", "qué tal", "a", "''", "A-6 km 20"})
    void ignoresTextsThatAreNotMunicipalities(String text) {
        assertEquals(List.of(), labels(text));
    }
}
