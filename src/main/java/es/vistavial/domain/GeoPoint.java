/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.domain;

/**
 * Coordenada geográfica WGS84 en grados decimales.
 *
 * @param lat latitud, entre -90 y 90
 * @param lon longitud, entre -180 y 180
 */
public record GeoPoint(double lat, double lon) {

    /** Diámetro medio de la Tierra. */
    private static final double EARTH_DIAMETER_KM = 12_742;
    /** Kilómetros por grado de latitud (y de longitud en el ecuador), para las proyecciones locales. */
    public static final double KM_PER_DEGREE = 111.195;

    /**
     * Comprueba que las coordenadas existan: latitud entre -90 y 90 y longitud entre -180 y 180.
     *
     * @throws IllegalArgumentException si alguna coordenada no es finita o está fuera de rango
     */
    public GeoPoint {
        if (!Double.isFinite(lat) || !Double.isFinite(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180) {
            throw new IllegalArgumentException("Coordenadas fuera de rango: " + lat + ", " + lon);
        }
    }

    /**
     * Distancia en kilómetros desde este punto hasta el segmento recto {@code a}–{@code b}: la distancia al
     * punto del segmento más próximo.
     * Usa una proyección equirrectangular local, precisa para tramos de decenas de kilómetros.
     *
     * @param a un extremo del segmento
     * @param b el otro extremo
     * @return la distancia en kilómetros
     */
    public double distanceToSegmentKm(GeoPoint a, GeoPoint b) {
        double cos = Math.cos(Math.toRadians((a.lat + b.lat) / 2));
        double bx = (b.lon - a.lon) * KM_PER_DEGREE * cos;
        double by = (b.lat - a.lat) * KM_PER_DEGREE;
        double px = (lon - a.lon) * KM_PER_DEGREE * cos;
        double py = (lat - a.lat) * KM_PER_DEGREE;
        double squared = bx * bx + by * by;
        double t = squared == 0 ? 0 : Math.clamp((px * bx + py * by) / squared, 0, 1);
        return Math.hypot(px - t * bx, py - t * by);
    }

    /**
     * Distancia ortodrómica (fórmula del haversine) en kilómetros.
     *
     * @param other el otro punto
     * @return la distancia en kilómetros
     */
    public double distanceKm(GeoPoint other) {
        double dLat = Math.toRadians(other.lat - lat);
        double dLon = Math.toRadians(other.lon - lon);
        double a = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(lat)) * Math.cos(Math.toRadians(other.lat)) * Math.pow(Math.sin(dLon / 2), 2);
        return EARTH_DIAMETER_KM * Math.asin(Math.sqrt(Math.min(1, a)));
    }
}
