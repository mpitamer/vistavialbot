/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.ports;

import java.time.Instant;

/**
 * Registro de lo que consulta cada usuario, para quien administra el bot.
 * Es independiente de los registros técnicos, que no guardan nada de lo que escriben los usuarios.
 */
public interface ActivityLog {

    /** Registro que no guarda nada. */
    ActivityLog NONE = (at, user, username, request) -> { };

    /**
     * Anota una consulta. No lanza excepciones: un fallo al anotar no debe impedir atender al usuario.
     *
     * @param at instante de la consulta
     * @param user identificador de Telegram del usuario
     * @param username su nombre de usuario sin la arroba, o vacío si no tiene
     * @param request descripción breve de lo que ha pedido
     */
    void record(Instant at, long user, String username, String request);
}
