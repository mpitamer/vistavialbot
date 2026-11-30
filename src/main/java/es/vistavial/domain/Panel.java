/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.domain;

/**
 * Panel de mensaje variable.
 *
 * @param id        identificador del controlador
 * @param road      carretera
 * @param pk        punto kilométrico, o {@code NaN}
 * @param direction sentido al que se dirige el mensaje
 * @param point     posición
 * @param province  provincia; puede estar vacía
 */
public record Panel(String id, String road, double pk, Direction direction, GeoPoint point, String province)
        implements Located {
}
