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

    public GeoPoint {
        if (!Double.isFinite(lat) || !Double.isFinite(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180) {
            throw new IllegalArgumentException("Coordenadas fuera de rango: " + lat + ", " + lon);
        }
    }

    /** Distancia ortodrómica (fórmula del haversine) en kilómetros. */
    public double distanceKm(GeoPoint other) {
        double dLat = Math.toRadians(other.lat - lat);
        double dLon = Math.toRadians(other.lon - lon);
        double a = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(lat)) * Math.cos(Math.toRadians(other.lat)) * Math.pow(Math.sin(dLon / 2), 2);
        return EARTH_DIAMETER_KM * Math.asin(Math.sqrt(Math.min(1, a)));
    }
}
