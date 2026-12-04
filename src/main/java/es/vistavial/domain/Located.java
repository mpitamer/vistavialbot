/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.domain;

/** Elemento con posición geográfica que puede indexarse espacialmente. */
public interface Located {

    /**
     * Posición del elemento, o {@code null} si la fuente no la publica.
     *
     * @return la posición, o {@code null}
     */
    GeoPoint point();
}
