/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
/**
 * Puertos de la arquitectura hexagonal: las interfaces que separan la lógica del bot de los adaptadores.
 *
 * <p>Gracias a ellas, el bot puede probarse con un Telegram y unas fuentes de datos simulados, y cambiar, por ejemplo,
 * de long polling a webhook sin tocar la lógica.
 */
package es.vistavial.ports;
