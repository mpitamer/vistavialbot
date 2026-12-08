/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.application;

import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.domain.Located;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * Franja de {@code widthKm} kilómetros a cada lado del segmento recto entre origen y destino.
 *
 * <p>Usa una proyección equirrectangular local, precisa para trayectos de cientos de kilómetros.
 * Los elementos encontrados se ordenan según su avance desde el origen.
 *
 * @param origin punto de partida
 * @param destination punto de llegada
 * @param widthKm anchura de la franja a cada lado del recorrido, en kilómetros
 */
public record Corridor(GeoPoint origin, GeoPoint destination, double widthKm) {

    /**
     * Interpreta {@code "40.42,-3.70 / 40.49,-3.87"}.
     *
     * @param text dos puntos «lat,lon» separados por «/» o «;»
     * @param widthKm anchura de la franja a cada lado, en kilómetros
     * @return el corredor
     * @throws IllegalArgumentException si no son dos puntos válidos
     */
    public static Corridor parse(String text, double widthKm) {
        String[] ends = text.split("[/;]", -1);
        if (ends.length != 2) {
            throw new IllegalArgumentException("Se esperaban dos puntos");
        }
        return new Corridor(point(ends[0]), point(ends[1]), widthKm);
    }

    /**
     * Interpreta «lat,lon» o «lat lon».
     *
     * @param text coordenadas en grados decimales
     * @return el punto
     * @throws IllegalArgumentException si no son dos números o están fuera de rango
     */
    static GeoPoint point(String text) {
        String[] latLon = text.strip().split("\\s*,\\s*|\\s+", -1);
        if (latLon.length != 2) {
            throw new IllegalArgumentException("Coordenada no válida: " + text);
        }
        return new GeoPoint(Double.parseDouble(latLon[0]), Double.parseDouble(latLon[1]));
    }

    /**
     * Distancia en línea recta entre origen y destino.
     *
     * @return la longitud en kilómetros
     */
    public double lengthKm() {
        return origin.distanceKm(destination);
    }

    /**
     * Coordenada este-oeste de {@code p} en km respecto al origen.
     *
     * @param p punto
     * @return la coordenada x en kilómetros
     */
    private double x(GeoPoint p) {
        double cos = Math.cos(Math.toRadians((origin.lat() + destination.lat()) / 2));
        return (p.lon() - origin.lon()) * GeoPoint.KM_PER_DEGREE * cos;
    }

    /**
     * Coordenada norte-sur de {@code p} en km respecto al origen.
     *
     * @param p punto
     * @return la coordenada y en kilómetros
     */
    private double y(GeoPoint p) {
        return (p.lat() - origin.lat()) * GeoPoint.KM_PER_DEGREE;
    }

    /**
     * Avance relativo (0 = origen, 1 = destino) de la proyección de {@code p} sobre el segmento.
     *
     * @param p punto
     * @return el avance, entre 0 y 1
     */
    double progress(GeoPoint p) {
        double dx = x(destination);
        double dy = y(destination);
        double squared = dx * dx + dy * dy;
        return squared == 0 ? 0 : Math.clamp((x(p) * dx + y(p) * dy) / squared, 0, 1);
    }

    /**
     * {@code true} si {@code p} está dentro de la franja.
     *
     * @param p punto
     * @return {@code true} si está a {@link #widthKm()} o menos del segmento
     */
    public boolean contains(GeoPoint p) {
        return p.distanceToSegmentKm(origin, destination) <= widthKm;
    }

    /**
     * {@code true} si el tramo {@code a}–{@code b} pasa a {@link #widthKm()} o menos del recorrido: lo cruza
     * o se acerca lo suficiente, aunque sus dos extremos queden fuera de la franja.
     *
     * @param a un extremo del tramo
     * @param b el otro extremo
     * @return {@code true} si el tramo alcanza la franja
     */
    public boolean reaches(GeoPoint a, GeoPoint b) {
        double ax = x(a);
        double ay = y(a);
        double bx = x(b);
        double by = y(b);
        double dx = x(destination);
        double dy = y(destination);
        if (crosses(0, 0, dx, dy, ax, ay, bx, by)) {
            return true;
        }
        double distance = Math.min(Math.min(segmentDistance(ax, ay, 0, 0, dx, dy), segmentDistance(bx, by, 0, 0, dx, dy)),
                Math.min(segmentDistance(0, 0, ax, ay, bx, by), segmentDistance(dx, dy, ax, ay, bx, by)));
        return distance <= widthKm;
    }

    /**
     * Incidencias que afectan al recorrido, ordenadas del origen al destino: las puntuales dentro de la
     * franja y las que ocupan un tramo que la cruza o se le acerca.
     *
     * @param incidents incidencias candidatas
     * @return las que afectan al recorrido
     */
    public List<Incident> incidents(Collection<Incident> incidents) {
        return incidents.stream()
                .filter(i -> i.point() != null && (i.isSegment() ? reaches(i.point(), i.endPoint()) : contains(i.point())))
                .sorted(Comparator.comparingDouble(i -> progress(i.point())))
                .toList();
    }

    /**
     * Distancia del punto (px, py) al segmento (ax, ay)–(bx, by), en el plano proyectado.
     *
     * @param px coordenada x del punto
     * @param py coordenada y del punto
     * @param ax coordenada x de un extremo del segmento
     * @param ay coordenada y de un extremo del segmento
     * @param bx coordenada x del otro extremo
     * @param by coordenada y del otro extremo
     * @return la distancia en kilómetros
     */
    private static double segmentDistance(double px, double py, double ax, double ay, double bx, double by) {
        double vx = bx - ax;
        double vy = by - ay;
        double squared = vx * vx + vy * vy;
        double t = squared == 0 ? 0 : Math.clamp(((px - ax) * vx + (py - ay) * vy) / squared, 0, 1);
        return Math.hypot(px - (ax + t * vx), py - (ay + t * vy));
    }

    /**
     * {@code true} si los segmentos p1–p2 y q1–q2 se cortan.
     *
     * @param p1x coordenada x del primer extremo de p
     * @param p1y coordenada y del primer extremo de p
     * @param p2x coordenada x del segundo extremo de p
     * @param p2y coordenada y del segundo extremo de p
     * @param q1x coordenada x del primer extremo de q
     * @param q1y coordenada y del primer extremo de q
     * @param q2x coordenada x del segundo extremo de q
     * @param q2y coordenada y del segundo extremo de q
     * @return {@code true} si se cortan
     */
    private static boolean crosses(double p1x, double p1y, double p2x, double p2y, double q1x, double q1y, double q2x,
            double q2y) {
        double d1 = cross(q2x - q1x, q2y - q1y, p1x - q1x, p1y - q1y);
        double d2 = cross(q2x - q1x, q2y - q1y, p2x - q1x, p2y - q1y);
        double d3 = cross(p2x - p1x, p2y - p1y, q1x - p1x, q1y - p1y);
        double d4 = cross(p2x - p1x, p2y - p1y, q2x - p1x, q2y - p1y);
        return d1 * d2 < 0 && d3 * d4 < 0;
    }

    /**
     * Producto vectorial en el plano.
     *
     * @param ax componente x del primer vector
     * @param ay componente y del primer vector
     * @param bx componente x del segundo vector
     * @param by componente y del segundo vector
     * @return el producto vectorial (positivo si b gira a la izquierda de a)
     */
    private static double cross(double ax, double ay, double bx, double by) {
        return ax * by - ay * bx;
    }

    /**
     * Elementos dentro de la franja, ordenados del origen al destino; los que no tienen posición se
     * descartan.
     *
     * @param <T> tipo de los elementos
     * @param items elementos candidatos
     * @return los que están dentro de la franja
     */
    public <T extends Located> List<T> filter(Collection<T> items) {
        return items.stream()
                .filter(i -> i.point() != null && contains(i.point()))
                .sorted(Comparator.comparingDouble(i -> progress(i.point())))
                .toList();
    }
}
