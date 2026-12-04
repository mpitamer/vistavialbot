/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Límites de Cataluña y del País Vasco, comprobados con localidades a ambos lados de cada uno. */
class RegionTest {

    /** Localidades de Cataluña, incluidas las próximas a Aragón, Andorra, Francia y la Comunidad Valenciana. */
    private static final Map<String, GeoPoint> CATALONIA = Map.ofEntries(
            Map.entry("Barcelona", new GeoPoint(41.39, 2.17)), Map.entry("Girona", new GeoPoint(41.98, 2.82)),
            Map.entry("Lleida", new GeoPoint(41.62, 0.62)), Map.entry("Tarragona", new GeoPoint(41.12, 1.25)),
            Map.entry("Alcanar", new GeoPoint(40.54, 0.48)), Map.entry("La Sénia", new GeoPoint(40.63, 0.29)),
            Map.entry("Vielha", new GeoPoint(42.70, 0.80)), Map.entry("La Seu d'Urgell", new GeoPoint(42.36, 1.46)),
            Map.entry("Puigcerdà", new GeoPoint(42.43, 1.93)), Map.entry("Seròs", new GeoPoint(41.46, 0.41)),
            Map.entry("Almacelles", new GeoPoint(41.73, 0.44)), Map.entry("La Jonquera", new GeoPoint(42.42, 2.87)),
            Map.entry("Portbou", new GeoPoint(42.425, 3.16)), Map.entry("Arnes", new GeoPoint(40.91, 0.26)));
    /** Localidades vecinas de Cataluña que no pertenecen a ella. */
    private static final Map<String, GeoPoint> NOT_CATALONIA = Map.ofEntries(
            Map.entry("Fraga", new GeoPoint(41.52, 0.35)), Map.entry("Perpiñán", new GeoPoint(42.69, 2.89)),
            Map.entry("Andorra la Vella", new GeoPoint(42.507, 1.52)), Map.entry("Vinaròs", new GeoPoint(40.47, 0.47)),
            Map.entry("Valderrobres", new GeoPoint(40.87, 0.15)), Map.entry("Mequinenza", new GeoPoint(41.37, 0.30)),
            Map.entry("Benasque", new GeoPoint(42.60, 0.52)), Map.entry("Prats de Molló", new GeoPoint(42.404, 2.479)),
            Map.entry("Le Perthus", new GeoPoint(42.465, 2.862)), Map.entry("Madrid", new GeoPoint(40.42, -3.70)));
    /** Localidades del País Vasco, incluidas las próximas a Cantabria, Burgos, La Rioja y Navarra. */
    private static final Map<String, GeoPoint> BASQUE_COUNTRY = Map.ofEntries(
            Map.entry("Bilbao", new GeoPoint(43.26, -2.93)), Map.entry("Vitoria-Gasteiz", new GeoPoint(42.85, -2.67)),
            Map.entry("Donostia", new GeoPoint(43.32, -1.98)), Map.entry("Irun", new GeoPoint(43.34, -1.79)),
            Map.entry("Laguardia", new GeoPoint(42.55, -2.58)), Map.entry("Oion", new GeoPoint(42.505, -2.43)),
            Map.entry("Labastida", new GeoPoint(42.59, -2.80)), Map.entry("Armiñón", new GeoPoint(42.72, -2.87)),
            Map.entry("Muskiz", new GeoPoint(43.32, -3.11)), Map.entry("Balmaseda", new GeoPoint(43.19, -3.19)),
            Map.entry("Orduña", new GeoPoint(42.99, -3.01)), Map.entry("Araia", new GeoPoint(42.89, -2.31)),
            Map.entry("Etxegarate", new GeoPoint(42.936, -2.226)), Map.entry("Tolosa", new GeoPoint(43.13, -2.07)));
    /** Localidades vecinas del País Vasco que no pertenecen a él. */
    private static final Map<String, GeoPoint> NOT_BASQUE_COUNTRY = Map.ofEntries(
            Map.entry("Castro Urdiales", new GeoPoint(43.38, -3.22)),
            Map.entry("Miranda de Ebro", new GeoPoint(42.687, -2.95)), Map.entry("Haro", new GeoPoint(42.58, -2.85)),
            Map.entry("Logroño", new GeoPoint(42.465, -2.445)), Map.entry("Altsasu", new GeoPoint(42.90, -2.17)),
            Map.entry("Pamplona", new GeoPoint(42.81, -1.64)), Map.entry("Leitza", new GeoPoint(43.08, -1.92)),
            Map.entry("Villasana de Mena", new GeoPoint(43.10, -3.28)), Map.entry("Santander", new GeoPoint(43.46, -3.80)));

    /** Cada localidad cae en su comunidad, y las vecinas, fuera. */
    @Test
    void placesTownsOnTheRightSideOfEachBorder() {
        CATALONIA.forEach((name, p) -> assertEquals(Optional.of(Region.CATALONIA), Region.of(p), name));
        BASQUE_COUNTRY.forEach((name, p) -> assertEquals(Optional.of(Region.BASQUE_COUNTRY), Region.of(p), name));
        NOT_CATALONIA.forEach((name, p) -> assertEquals(Optional.empty(), Region.of(p).filter(Region.CATALONIA::equals),
                name));
        NOT_BASQUE_COUNTRY.forEach((name, p) -> assertEquals(Optional.empty(), Region.of(p), name));
        assertEquals(Optional.empty(), Region.of(null));
    }

    /** Las provincias se reconocen con o sin tildes y en castellano o en la lengua cooficial. */
    @Test
    void recognisesProvinces() {
        assertEquals(Optional.of(Region.CATALONIA), Region.ofProvince("Lleida"));
        assertEquals(Optional.of(Region.CATALONIA), Region.ofProvince("Gerona"));
        assertEquals(Optional.of(Region.BASQUE_COUNTRY), Region.ofProvince("Araba/Álava"));
        assertEquals(Optional.of(Region.BASQUE_COUNTRY), Region.ofProvince("Guipúzcoa"));
        assertEquals(Optional.of(Region.BASQUE_COUNTRY), Region.ofProvince("BIZKAIA"));
        assertEquals(Optional.empty(), Region.ofProvince("Madrid"));
        assertEquals(Optional.empty(), Region.ofProvince(""));
    }
}
