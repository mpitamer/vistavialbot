/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.domain;

import java.util.Locale;

/** Gravedad publicada por la fuente (DATEX II {@code severity} / {@code overallSeverity}). */
public enum Severity {
    /** La fuente no la publica (el Servei Català de Trànsit y el Gobierno Vasco, por ejemplo). */
    UNKNOWN,
    /** Baja ({@code low} o {@code lowest}). */
    LOW,
    /** Media. */
    MEDIUM,
    /** Alta. */
    HIGH,
    /** Máxima ({@code highest} o {@code veryHigh}). */
    HIGHEST;

    /**
     * Interpreta un valor DATEX II; los desconocidos se tratan como {@link #UNKNOWN}.
     *
     * @param raw valor publicado; puede ser {@code null}
     * @return la gravedad
     */
    public static Severity parse(String raw) {
        if (raw == null) {
            return UNKNOWN;
        }
        return switch (raw.toLowerCase(Locale.ROOT).strip()) {
            case "low", "lowest" -> LOW;
            case "medium" -> MEDIUM;
            case "high" -> HIGH;
            case "highest", "veryhigh" -> HIGHEST;
            default -> UNKNOWN;
        };
    }

    /**
     * La mayor de las dos gravedades.
     *
     * @param other la otra gravedad
     * @return la mayor de las dos
     */
    public Severity max(Severity other) {
        return other.ordinal() > ordinal() ? other : this;
    }
}
