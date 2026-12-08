/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.domain;

import java.util.Optional;
import java.util.Set;

/**
 * Comunidades en las que la DGT no gestiona el tráfico: allí los datos proceden de sus propios organismos y
 * algunas funciones no se comportan igual que en el resto de España.
 *
 * <p>Los límites son polígonos simplificados (unos pocos kilómetros de precisión), suficientes para decidir
 * qué aviso informativo se muestra.
 * Se comprueban, entre otras, ciudades a ambos lados de cada límite: Fraga, Perpiñán, Andorra la Vella,
 * Castro Urdiales, Miranda de Ebro, Logroño o Altsasu quedan fuera.
 */
public enum Region {
    /** Cataluña: Servei Català de Trànsit. */
    CATALONIA(Set.of("barcelona", "girona", "gerona", "lleida", "lerida", "tarragona"),
            3.40, 42.35, 3.17, 42.44, 2.87, 42.465, 2.65, 42.42, 2.50, 42.37, 2.20, 42.43, 1.98, 42.47, 1.73, 42.48,
            1.45, 42.43, 1.40, 42.62, 1.35, 42.73, 0.95, 42.80, 0.75, 42.87, 0.65, 42.78, 0.72, 42.55, 0.66, 42.30, 0.58, 42.05, 0.42, 41.82,
            0.40, 41.60, 0.38, 41.45, 0.36, 41.25, 0.25, 40.95, 0.28, 40.63, 0.52, 40.52, 1.00, 40.55, 2.40, 41.15,
            3.50, 41.80),
    /** País Vasco: Dirección de Tráfico del Gobierno Vasco. */
    BASQUE_COUNTRY(Set.of("bizkaia", "vizcaya", "gipuzkoa", "guipuzcoa", "araba", "alava", "araba/alava",
            "alava/araba"),
            -3.16, 43.46, -3.16, 43.33, -3.45, 43.28, -3.45, 43.17, -3.25, 43.15, -3.12, 43.08, -3.05, 42.97,
            -3.15, 42.88, -3.00, 42.78, -2.95, 42.715, -2.92, 42.695, -2.90, 42.65, -2.81, 42.56, -2.55, 42.48,
            -2.40, 42.49, -2.28, 42.60, -2.24, 42.86, -2.21, 42.95, -2.15, 43.02, -2.02, 43.08, -1.95, 43.20, -1.80, 43.25, -1.73, 43.30, -1.78, 43.40,
            -1.78, 43.46);

    /** Provincias de la comunidad, en minúsculas y sin tildes (véase {@link Roads#fold(String)}). */
    private final Set<String> provinces;
    /** Vértices del límite: longitud y latitud alternadas. */
    private final double[] polygon;

    /**
     * Asocia las provincias y el límite de la comunidad.
     *
     * @param provinces nombres de sus provincias, sin tildes y en minúsculas, en castellano y en la lengua
     * cooficial
     * @param polygon vértices del límite simplificado: longitud y latitud alternadas
     */
    Region(Set<String> provinces, double... polygon) {
        this.provinces = provinces;
        this.polygon = polygon;
    }

    /**
     * Comunidad en la que cae el punto, si es una de estas.
     *
     * @param p punto; puede ser {@code null}
     * @return la comunidad, o vacío si el punto no está en ninguna de estas (o es {@code null})
     */
    public static Optional<Region> of(GeoPoint p) {
        if (p == null) {
            return Optional.empty();
        }
        for (Region region : values()) {
            if (region.contains(p)) {
                return Optional.of(region);
            }
        }
        return Optional.empty();
    }

    /**
     * Comunidad a la que pertenece una provincia (con o sin tildes, en castellano o en la lengua cooficial).
     *
     * @param province nombre de la provincia
     * @return la comunidad, o vacío si la provincia no es de ninguna de estas
     */
    public static Optional<Region> ofProvince(String province) {
        String folded = Roads.fold(province);
        for (Region region : values()) {
            if (region.provinces.contains(folded)) {
                return Optional.of(region);
            }
        }
        return Optional.empty();
    }

    /**
     * Indica si el punto está dentro del límite (algoritmo del rayo: cuenta los lados que cruza hacia el
     * este).
     *
     * @param p punto
     * @return {@code true} si el punto está dentro
     */
    public boolean contains(GeoPoint p) {
        boolean inside = false;
        int n = polygon.length / 2;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double xi = polygon[2 * i];
            double yi = polygon[2 * i + 1];
            double xj = polygon[2 * j];
            double yj = polygon[2 * j + 1];
            if (yi > p.lat() != yj > p.lat() && p.lon() < (xj - xi) * (p.lat() - yi) / (yj - yi) + xi) {
                inside = !inside;
            }
        }
        return inside;
    }
}
