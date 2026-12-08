/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.ports;

import es.vistavial.domain.Camera;
import java.io.IOException;
import java.time.Instant;

/** Descarga (y normalmente almacena en caché) las imágenes de las cámaras. */
public interface ImageProvider {

    /**
     * Imagen descargada.
     *
     * @param jpeg       bytes JPEG
     * @param capturedAt hora de la imagen según el servidor ({@code Last-Modified}), o {@code null}
     * @param fallback   no se pudo obtener una imagen nueva (falló la red o el servidor, o la imagen recibida era
     *                   ilegible o negra) y esta es la última válida que se tenía
     */
    record Snapshot(byte[] jpeg, Instant capturedAt, boolean fallback) {

        /**
         * Imagen que no es de respaldo: se obtuvo o se confirmó con el servidor en la última comprobación.
         *
         * @param jpeg imagen en JPEG
         * @param capturedAt instante en que la fuente generó la imagen, o {@code null} si no se conoce
         */
        public Snapshot(byte[] jpeg, Instant capturedAt) {
            this(jpeg, capturedAt, false);
        }
    }

    /**
     * Devuelve la imagen actual de la cámara.
     *
     * @param camera cámara cuya imagen se pide
     * @return la imagen y su instante de captura
     * @throws IOException si la imagen no está disponible, está vacía o es ilegible
     * @throws InterruptedException si se interrumpe la descarga
     */
    Snapshot image(Camera camera) throws IOException, InterruptedException;

    /**
     * Como {@link #image(Camera)}, pero con {@code refresh} se comprueba en el servidor si hay una imagen más reciente
     * aunque la de la caché sea de hace pocos segundos (botón «Actualizar»).
     *
     * @param camera cámara cuya imagen se pide
     * @param refresh {@code true} para comprobar en el servidor si hay una imagen más reciente
     * @return la imagen y su instante de captura
     * @throws IOException si la imagen no está disponible, está vacía o es ilegible
     * @throws InterruptedException si se interrumpe la descarga
     */
    default Snapshot image(Camera camera, boolean refresh) throws IOException, InterruptedException {
        return image(camera);
    }

    /**
     * Indica si la imagen de la cámara está en caché y {@link #image(Camera)} la devolvería al momento, sin consultar
     * al servidor. Sirve para no mostrar «enviando foto…» cuando la respuesta va a ser inmediata.
     *
     * @param camera cámara
     * @return {@code true} si se serviría desde la caché sin esperar a la red
     */
    default boolean isFresh(Camera camera) {
        return false;
    }

    /**
     * Número de imágenes en caché.
     *
     * @return número de imágenes guardadas en la caché
     */
    int cached();
}
