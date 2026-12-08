/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import es.vistavial.adapters.telegram.TelegramClient.TelegramException;
import es.vistavial.ports.MessageGateway;
import es.vistavial.ports.UpdateSource;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Recibe actualizaciones con {@code getUpdates} (long polling), adecuado para ejecutar el bot en local sin
 * exponer ningún puerto.
 * Los errores de red se reintentan con espera exponencial (máximo 30 s).
 */
public final class LongPollingSource implements UpdateSource {

    /** Registro de la clase. */
    private static final Logger log = LoggerFactory.getLogger(LongPollingSource.class);
    /** Conflictos 409 seguidos tolerados (al reiniciar, la instancia anterior puede tardar en cerrarse). */
    static final int MAX_CONFLICTS = 5;
    /** Tipos de actualización que se piden a Telegram. */
    static final List<String> ALLOWED_UPDATES = List.of("message", "edited_message", "callback_query", "inline_query");

    /** Cliente de la Bot API. */
    private final MessageGateway api;
    /** {@code false} tras {@link #close()}. */
    private volatile boolean running = true;
    /** Hilo que ejecuta {@link #run}, para interrumpirlo al cerrar. */
    private volatile Thread worker;

    /**
     * Crea la fuente sobre el cliente de la Bot API.
     *
     * @param api cliente de la Bot API
     */
    public LongPollingSource(MessageGateway api) {
        this.api = api;
    }

    @Override
    public void run(Consumer<JsonNode> receiver) throws Exception {
        worker = Thread.currentThread();
        long offset = 0;
        int backoff = 1;
        int conflicts = 0;
        while (running) {
            try {
                JsonNode updates = api.call("getUpdates",
                        Map.of("offset", offset, "timeout", 30, "allowed_updates", ALLOWED_UPDATES));
                for (JsonNode update : updates) {
                    offset = update.path("update_id").asLong() + 1;
                    try {
                        receiver.accept(update);
                    } catch (RuntimeException e) {
                        log.error("Actualización {} descartada por un error inesperado", offset - 1, e);
                    }
                }
                backoff = 1;
                conflicts = 0;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (TelegramException e) {
                if (e.code() == 401 || e.code() == 404) {
                    throw e;
                }
                // 409: otra instancia está leyendo actualizaciones.
                // Al reiniciar el bot, la anterior puede tardar unos segundos en cerrarse; solo se abandona
                // si el conflicto persiste.
                if (e.code() == 409 && ++conflicts > MAX_CONFLICTS) {
                    throw e;
                }
                backoff = pause(backoff, e);
            } catch (Exception e) {
                if (!running) {
                    return;
                }
                backoff = pause(backoff, e);
            }
        }
    }

    /**
     * Espera antes de reintentar y devuelve la espera siguiente (el doble, hasta 30 s).
     *
     * @param seconds espera actual, en segundos
     * @param cause error que obliga a reintentar (se registra sin la URL, que contiene el token)
     * @return la espera siguiente, en segundos
     */
    private int pause(int seconds, Exception cause) {
        // Se registra el código de Telegram (409 = otra instancia, 429 = límite, 5xx = Telegram) para poder
        // diagnosticar; nunca la URL, que contiene el token.
        String reason = cause instanceof TelegramException t ? "Telegram " + t.code() + ": " + t.description()
                : cause.getClass().getSimpleName();
        log.warn("Conexión con Telegram interrumpida ({}). Reintento en {} s.", reason, seconds);
        try {
            Thread.sleep(1000L * seconds);
        } catch (InterruptedException e) {
            // Se detiene el bot durante la espera: se conserva la interrupción y el bucle termina, sin que
            // run() la propague como si fuera un error.
            Thread.currentThread().interrupt();
        }
        return Math.min(30, seconds * 2);
    }

    @Override
    public void close() {
        stop();
    }

    /**
     * Detiene la recepción desde otro hilo (por ejemplo, al cerrar la ventana del bot): {@link #run} termina
     * y el resto de recursos se cierran en orden al salir de su bloque.
     */
    public void stop() {
        running = false;
        Thread t = worker;
        if (t != null) {
            t.interrupt();
        }
    }
}
