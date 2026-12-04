/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.application;

import es.vistavial.domain.Incident;
import es.vistavial.domain.IncidentType;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;

/**
 * Semáforo que resume las incidencias de una zona. Cada nivel combina color, icono y texto para no depender solo
 * del color.
 */
public enum TrafficLevel {
    /** Todavía no se ha descargado ningún parte de incidencias. */
    NO_DATA("⚪"),
    /** El último parte tiene más de {@link #MAX_AGE}: no se puede afirmar que no haya incidencias. */
    STALE("⚪"),
    /** Sin incidencias en la zona. */
    CLEAR("🟢"),
    /** Solo incidencias leves (obras, restricciones…). */
    MINOR("🟡"),
    /** Retenciones. */
    CONGESTION("🟠"),
    /** Accidentes u otras incidencias graves. */
    SEVERE("🔴"),
    /** Algún corte de tráfico. */
    CLOSURE("🔴");

    /** Antigüedad a partir de la cual el parte de incidencias se considera desactualizado. */
    public static final Duration MAX_AGE = Duration.ofMinutes(15);

    /** Círculo de color del nivel. */
    private final String icon;

    /**
     * Asocia el icono de color al nivel.
     *
     * @param icon círculo de color
     */
    TrafficLevel(String icon) {
        this.icon = icon;
    }

    /**
     * Círculo de color del nivel (siempre se muestra junto a su texto).
     *
     * @return el círculo de color
     */
    public String icon() {
        return icon;
    }

    /**
     * Resume las incidencias de una zona en un nivel, de más a menos grave.
     *
     * @param incidents incidencias de la zona
     * @param updated   fecha del parte de incidencias, o {@code null} si aún no hay
     * @param now       instante actual
     * @return el nivel
     */
    public static TrafficLevel of(Collection<Incident> incidents, Instant updated, Instant now) {
        if (updated == null) {
            return NO_DATA;
        }
        if (updated.isBefore(now.minus(MAX_AGE))) {
            return STALE;
        }
        if (incidents.stream().anyMatch(i -> i.type() == IncidentType.CLOSURE)) {
            return CLOSURE;
        }
        if (incidents.stream().anyMatch(Incident::severe)) {
            return SEVERE;
        }
        if (incidents.stream().anyMatch(i -> i.type() == IncidentType.CONGESTION)) {
            return CONGESTION;
        }
        return incidents.isEmpty() ? CLEAR : MINOR;
    }
}
