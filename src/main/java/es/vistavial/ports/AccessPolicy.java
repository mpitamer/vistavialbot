/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.ports;

/** Decide quién puede usar el bot. */
@FunctionalInterface
public interface AccessPolicy {

    /** Todos pueden usar el bot. */
    AccessPolicy OPEN = user -> true;

    /**
     * Indica si un usuario puede usar el bot.
     *
     * @param user identificador de Telegram del usuario
     * @return {@code true} si puede
     */
    boolean allows(long user);
}
