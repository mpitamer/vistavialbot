/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.domain;

/**
 * Cámara de tráfico.
 *
 * @param id          identificador único dentro de la fuente
 * @param road        nombre de la carretera tal como lo publica la fuente (p. ej. {@code A-62})
 * @param pk          punto kilométrico, o {@code NaN} si no se publica
 * @param direction   sentido que enfoca la cámara
 * @param point       posición
 * @param destination destino indicado en la señalización (p. ej. «BURGOS»); puede estar vacío
 * @param province    provincia; puede estar vacía
 * @param imageUrl    URL de la imagen JPEG
 * @param source      organismo que publica la cámara
 */
public record Camera(String id, String road, double pk, Direction direction, GeoPoint point, String destination,
        String province, String imageUrl, String source) implements Located {

    /** Normaliza los textos opcionales: el destino y la provincia ausentes se guardan como cadena vacía. */
    public Camera {
        destination = destination == null ? "" : destination;
        province = province == null ? "" : province;
    }

    /**
     * {@code true} si la fuente publica el punto kilométrico de la cámara.
     *
     * @return {@code true} si tiene PK
     */
    public boolean hasPk() {
        return Double.isFinite(pk);
    }
}
