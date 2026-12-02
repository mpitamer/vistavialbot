/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.application;

import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Índice inmutable para buscar las incidencias que afectan a un punto, teniendo en cuenta su tramo completo.
 *
 * <p>Las incidencias puntuales se buscan en una {@link GeoGrid} por su posición. Las que ocupan un tramo (un corte de
 * 15 km, unas obras largas) se comprueban además por su distancia al tramo: así un punto situado a mitad del tramo las
 * encuentra aunque esté lejos de su inicio. Hay pocas incidencias con tramo (unos cientos), de modo que recorrerlas
 * en cada búsqueda cuesta menos de un milisegundo.
 */
public final class IncidentIndex {

    /** Índice por posición de inicio. */
    private final GeoGrid<Incident> grid;
    /** Incidencias con tramo conocido, que se comprueban por su distancia al tramo. */
    private final List<Incident> segments;

    /** Indexa las incidencias; las que no tienen posición se ignoran. */
    public IncidentIndex(Collection<Incident> incidents) {
        this.grid = new GeoGrid<>(incidents);
        this.segments = incidents.stream().filter(Incident::isSegment).toList();
    }

    /** Índice vacío, mientras se descarga el primer parte. */
    public static IncidentIndex empty() {
        return new IncidentIndex(List.of());
    }

    /**
     * Incidencias a {@code radiusKm} o menos de {@code point}, medidos hasta su tramo si lo tienen, ordenadas de más a
     * menos cercana.
     */
    public List<Incident> near(GeoPoint point, double radiusKm) {
        var found = new LinkedHashSet<Incident>();
        for (Incident i : grid.near(point, radiusKm)) {
            if (i.distanceKm(point) <= radiusKm) {
                found.add(i);
            }
        }
        for (Incident i : segments) {
            if (i.distanceKm(point) <= radiusKm) {
                found.add(i);
            }
        }
        return found.stream().sorted(Comparator.comparingDouble(i -> i.distanceKm(point))).toList();
    }
}
