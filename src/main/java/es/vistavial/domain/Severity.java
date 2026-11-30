/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.domain;

import java.util.Locale;

/** Gravedad publicada por la fuente (DATEX II {@code severity} / {@code overallSeverity}). */
public enum Severity {
    UNKNOWN, LOW, MEDIUM, HIGH, HIGHEST;

    /** Interpreta un valor DATEX II; los desconocidos se tratan como {@link #UNKNOWN}. */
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

    /** La mayor de las dos gravedades. */
    public Severity max(Severity other) {
        return other.ordinal() > ordinal() ? other : this;
    }
}
