/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
/**
 * Puertos de la arquitectura hexagonal: las interfaces que separan la lógica del bot de los adaptadores.
 *
 * <p>Gracias a ellas, el bot puede probarse con un Telegram y unas fuentes de datos simulados, y cambiar, por
 * ejemplo, de long polling a webhook sin tocar la lógica.
 *
 * <p><b>Dependencias permitidas:</b> {@link es.vistavial.domain}, {@link es.vistavial.application} y, como
 * excepción, {@code JsonNode} de Jackson: {@code MessageGateway} y {@code UpdateSource} intercambian las
 * respuestas y actualizaciones de Telegram tal como llegan, sin un modelo propio.
 * Cada puerto lo implementa un adaptador: {@code TrafficSource} ({@code adapters.dgt}), {@code ImageProvider}
 * ({@code adapters.cache}), {@code UserRepository} ({@code adapters.persistence}), {@code MessageGateway} y
 * {@code UpdateSource} ({@code adapters.telegram}).
 */
package es.vistavial.ports;
