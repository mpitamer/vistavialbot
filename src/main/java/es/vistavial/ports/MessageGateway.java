/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.ports;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;

/** Acceso a los métodos de la Bot API de Telegram. */
public interface MessageGateway {

    /**
     * Invoca un método de la Bot API.
     *
     * @param method  nombre del método, p. ej. {@code sendMessage}
     * @param fields  parámetros; los valores no textuales se serializan como JSON
     * @param uploads ficheros que se envían como multipart, referenciados con {@code attach://nombre}
     * @return el campo {@code result} de la respuesta
     * @throws Exception si Telegram rechaza la petición o falla la red
     */
    JsonNode call(String method, Map<String, Object> fields, Map<String, byte[]> uploads) throws Exception;

    /**
     * Invoca un método sin ficheros adjuntos.
     *
     * @param method nombre del método, p. ej. {@code sendMessage}
     * @param fields parámetros; los valores no textuales se serializan como JSON
     * @return el campo {@code result} de la respuesta
     * @throws Exception si Telegram rechaza la petición o falla la red
     */
    default JsonNode call(String method, Map<String, Object> fields) throws Exception {
        return call(method, fields, Map.of());
    }
}
