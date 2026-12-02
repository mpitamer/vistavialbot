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
     * @param fallback   el servidor falló al comprobar si había una imagen nueva y esta es la última que se obtuvo
     */
    record Snapshot(byte[] jpeg, Instant capturedAt, boolean fallback) {

        /** Imagen obtenida (o comprobada) correctamente ahora. */
        public Snapshot(byte[] jpeg, Instant capturedAt) {
            this(jpeg, capturedAt, false);
        }
    }

    /**
     * Devuelve la imagen actual de la cámara.
     *
     * @throws IOException si la imagen no está disponible, está vacía o es ilegible
     */
    Snapshot image(Camera camera) throws IOException, InterruptedException;

    /**
     * Como {@link #image(Camera)}, pero con {@code refresh} se comprueba en el servidor si hay una imagen más reciente
     * aunque la de la caché sea de hace pocos segundos (botón «Actualizar»).
     */
    default Snapshot image(Camera camera, boolean refresh) throws IOException, InterruptedException {
        return image(camera);
    }

    /** Número de imágenes en caché. */
    int cached();
}
