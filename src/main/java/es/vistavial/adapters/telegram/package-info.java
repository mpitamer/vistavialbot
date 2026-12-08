/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
/**
 * Adaptador de Telegram: cliente de la Bot API, recepción por long polling, pantallas, textos, teclados y
 * alertas programadas.
 *
 * <p>{@link es.vistavial.adapters.telegram.BotController} recibe las actualizaciones y decide qué pantalla
 * mostrar; las pantallas están repartidas en grupos por parte del menú ({@code CameraScreens},
 * {@code FavoriteScreens}, {@code AlertScreens}…), reunidos en {@code Screens}.
 * {@link es.vistavial.adapters.telegram.Views} y {@link es.vistavial.adapters.telegram.Texts} dan el formato
 * y los textos de cada mensaje.
 *
 * <p><b>Concurrencia:</b> las acciones de cada usuario se ejecutan en orden en su carril
 * ({@link es.vistavial.adapters.telegram.UserLanes}), y las de usuarios distintos, en paralelo con hilos
 * virtuales.
 * {@link es.vistavial.adapters.telegram.SendLimiter} reparte el límite global de envíos de Telegram dando
 * prioridad a las respuestas, y {@link es.vistavial.adapters.telegram.AlertScheduler} entrega alertas y
 * avisos en segundo plano con un número limitado de entregas simultáneas.
 */
package es.vistavial.adapters.telegram;
