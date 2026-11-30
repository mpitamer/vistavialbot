/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.ports;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.function.Consumer;

/**
 * Origen de las actualizaciones de Telegram.
 *
 * <p>La versión local usa long polling. Para desplegar con webhook o en un entorno serverless basta con otra
 * implementación que entregue cada actualización al mismo consumidor.
 */
public interface UpdateSource extends AutoCloseable {

    /** Bloquea el hilo actual entregando actualizaciones hasta que se llame a {@link #close()}. */
    void run(Consumer<JsonNode> receiver) throws Exception;

    @Override
    void close();
}
