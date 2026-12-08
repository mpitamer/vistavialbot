/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
/**
 * Caché de imágenes de las cámaras con revalidación condicional ({@code If-Modified-Since} e
 * {@code If-None-Match}).
 *
 * <p>Implementa {@link es.vistavial.ports.ImageProvider}.
 * Reutiliza el cliente HTTP de {@code adapters.dgt} para que todas las descargas compartan límites de tiempo
 * y cabeceras.
 */
package es.vistavial.adapters.cache;
