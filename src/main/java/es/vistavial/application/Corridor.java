/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.application;

import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Located;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * Franja de {@code widthKm} kilómetros a cada lado del segmento recto entre origen y destino.
 *
 * <p>Usa una proyección equirrectangular local, precisa para trayectos de cientos de kilómetros. Los elementos
 * encontrados se ordenan según su avance desde el origen.
 */
public record Corridor(GeoPoint origin, GeoPoint destination, double widthKm) {

    /** Kilómetros por grado de latitud. */
    private static final double KM_PER_DEGREE = 111.195;

    /** Interpreta {@code "40.42,-3.70 / 40.49,-3.87"}. */
    public static Corridor parse(String text, double widthKm) {
        String[] ends = text.split("[/;→>]|\\s+a\\s+", -1);
        if (ends.length != 2) {
            throw new IllegalArgumentException("Se esperaban dos puntos");
        }
        return new Corridor(point(ends[0]), point(ends[1]), widthKm);
    }

    /** Interpreta «lat,lon» o «lat lon». */
    static GeoPoint point(String text) {
        String[] latLon = text.strip().split("\\s*,\\s*|\\s+", -1);
        if (latLon.length != 2) {
            throw new IllegalArgumentException("Coordenada no válida: " + text);
        }
        return new GeoPoint(Double.parseDouble(latLon[0]), Double.parseDouble(latLon[1]));
    }

    /** Distancia en línea recta entre origen y destino. */
    public double lengthKm() {
        return origin.distanceKm(destination);
    }

    /** Coordenada este-oeste de {@code p} en km respecto al origen. */
    private double x(GeoPoint p) {
        return (p.lon() - origin.lon()) * KM_PER_DEGREE * Math.cos(Math.toRadians((origin.lat() + destination.lat()) / 2));
    }

    /** Coordenada norte-sur de {@code p} en km respecto al origen. */
    private double y(GeoPoint p) {
        return (p.lat() - origin.lat()) * KM_PER_DEGREE;
    }

    /** Avance relativo (0 = origen, 1 = destino) de la proyección de {@code p} sobre el segmento. */
    double progress(GeoPoint p) {
        double dx = x(destination);
        double dy = y(destination);
        double squared = dx * dx + dy * dy;
        return squared == 0 ? 0 : Math.clamp((x(p) * dx + y(p) * dy) / squared, 0, 1);
    }

    /** {@code true} si {@code p} está dentro de la franja. */
    public boolean contains(GeoPoint p) {
        double t = progress(p);
        return Math.hypot(x(p) - t * x(destination), y(p) - t * y(destination)) <= widthKm;
    }

    /** Elementos dentro de la franja, ordenados del origen al destino; los que no tienen posición se descartan. */
    public <T extends Located> List<T> filter(Collection<T> items) {
        return items.stream()
                .filter(i -> i.point() != null && contains(i.point()))
                .sorted(Comparator.comparingDouble(i -> progress(i.point())))
                .toList();
    }
}
