/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.domain;

import java.util.Locale;

/**
 * Sentido de circulación respecto al punto kilométrico.
 *
 * <p>{@link #UP} (creciente) significa que el PK aumenta al circular; {@link #DOWN} (decreciente), que
 * disminuye.
 * Los nombres de las constantes se guardan en la base de datos, por lo que no deben cambiar.
 */
public enum Direction {
    /** Creciente: el PK aumenta en el sentido de la marcha. */
    UP("⬆️"),
    /** Decreciente: el PK disminuye en el sentido de la marcha. */
    DOWN("⬇️"),
    /** Ambos sentidos (también: «cualquier sentido» en las búsquedas). */
    BOTH("↕️"),
    /** La fuente no publica el sentido. */
    UNKNOWN("•");

    /** Flecha que representa el sentido. */
    private final String icon;

    /**
     * Asocia el icono al sentido.
     *
     * @param icon flecha que representa el sentido
     */
    Direction(String icon) {
        this.icon = icon;
    }

    /**
     * Flecha del sentido (siempre se muestra junto a su nombre, salvo en botones).
     *
     * @return la flecha (un punto si el sentido es desconocido)
     */
    public String icon() {
        return icon;
    }

    /**
     * Interpreta los valores DATEX II ({@code positive}, {@code negative}, {@code both}) y sus equivalentes
     * en español.
     *
     * @param raw valor publicado por la fuente o escrito por el usuario; puede ser {@code null}
     * @return el sentido, o {@link #UNKNOWN} si no se reconoce
     */
    public static Direction parse(String raw) {
        if (raw == null) {
            return UNKNOWN;
        }
        return switch (raw.toLowerCase(Locale.ROOT).strip()) {
            case "positive", "increasing", "creciente", "ascendente", "up" -> UP;
            case "negative", "decreasing", "decreciente", "descendente", "down" -> DOWN;
            case "both", "bothdirections", "ambos", "ambas" -> BOTH;
            default -> UNKNOWN;
        };
    }

    /**
     * Indica si un elemento con este sentido debe mostrarse cuando el usuario pide {@code requested}.
     *
     * <p>Un elemento sin sentido publicado ({@link #UNKNOWN}, como las cámaras del Servei Català de Trànsit)
     * puede enfocar cualquiera de los dos, así que se muestra siempre: ocultarlo dejaría sin cámaras a quien
     * prefiere un sentido concreto.
     *
     * @param requested sentido que pide el usuario
     * @return {@code true} si el elemento se debe mostrar
     */
    public boolean matches(Direction requested) {
        return requested == BOTH || this == requested || this == BOTH || this == UNKNOWN;
    }

    /**
     * Sentido contrario; {@link #BOTH} y {@link #UNKNOWN} no tienen contrario.
     *
     * @return el sentido contrario, o este mismo si no tiene
     */
    public Direction opposite() {
        return switch (this) {
            case UP -> DOWN;
            case DOWN -> UP;
            default -> this;
        };
    }
}
