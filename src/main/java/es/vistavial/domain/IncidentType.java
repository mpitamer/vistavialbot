/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.domain;

/**
 * Categoría de una incidencia, ordenada de mayor a menor impacto para la circulación.
 *
 * <p>Cada categoría tiene un icono propio para que se distinga sin depender solo del color.
 */
public enum IncidentType {
    /** Corte total de la carretera o de una calzada. */
    CLOSURE("⛔", true),
    /** Accidente. */
    ACCIDENT("💥", true),
    /** Retención o circulación lenta. */
    CONGESTION("🚗", false),
    /** Vialidad invernal: nieve, hielo, cadenas. */
    WINTER("❄️", false),
    /** Meteorología adversa: niebla, viento, lluvia intensa. */
    WEATHER("🌫️", false),
    /** Obstáculo en la vía: desprendimientos, objetos, animales, incendios. */
    OBSTACLE("🪨", false),
    /** Vehículo averiado o detenido, transporte especial. */
    VEHICLE("🚙", false),
    /** Obras y mantenimiento. */
    ROADWORKS("🚧", false),
    /** Restricción de carriles, velocidad, peso o dimensiones. */
    RESTRICTION("🚫", false),
    /** Cualquier otra incidencia. */
    OTHER("⚠️", false);

    /** Icono de la categoría. */
    private final String icon;
    /** {@code true} si la categoría justifica un aviso proactivo. */
    private final boolean critical;

    /**
     * Asocia el icono y si la categoría justifica un aviso.
     *
     * @param icon icono de la categoría
     * @param critical {@code true} si la categoría justifica un aviso proactivo
     */
    IncidentType(String icon, boolean critical) {
        this.icon = icon;
        this.critical = critical;
    }

    /**
     * Icono de la categoría (siempre se muestra junto a su nombre).
     *
     * @return el icono
     */
    public String icon() {
        return icon;
    }

    /**
     * Cortes y accidentes: categorías que justifican un aviso proactivo.
     *
     * @return {@code true} si es un corte o un accidente
     */
    public boolean critical() {
        return critical;
    }
}
