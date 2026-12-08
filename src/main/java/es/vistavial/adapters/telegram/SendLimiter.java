/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Reparte los envíos a Telegram para no superar su límite global (unos 30 mensajes por segundo para todo el
 * bot), dando prioridad a quien está usando el bot sobre los envíos en segundo plano (alertas programadas y
 * avisos).
 *
 * <p>Es un cubo de fichas: admite ráfagas de hasta {@code capacity} envíos y, después, {@code perSecond} por
 * segundo.
 * Las respuestas a los usuarios reservan su turno aunque el cubo esté vacío (quedan «en deuda» y esperan su
 * parte del ritmo), así que se atienden por orden de llegada.
 * Los envíos en segundo plano, en cambio, solo salen cuando hay fichas de sobra: nunca dejan deuda y,
 * mientras alguien espera respuesta, aguardan.
 * Así, cientos de alertas a la misma hora salen a todo el ritmo que permite Telegram cuando nadie más está
 * usando el bot, sin retrasar a quien sí lo usa.
 */
final class SendLimiter {

    /** Métodos que cuentan para el límite global de Telegram. */
    private static final Set<String> LIMITED = Set.of("sendMessage", "sendPhoto", "sendMediaGroup", "sendVenue",
            "editMessageText", "editMessageMedia", "editMessageReplyMarkup", "deleteMessage");
    /** Indica que el hilo actual está enviando en segundo plano (ver {@link #background}). */
    private static final ThreadLocal<Boolean> BACKGROUND = ThreadLocal.withInitial(() -> false);
    /** Espera máxima entre comprobaciones de un envío en segundo plano. */
    private static final long MAX_BACKGROUND_POLL_NANOS = Duration.ofMillis(200).toNanos();

    /** Mensajes por segundo que se reponen. */
    private final double perSecond;
    /** Máximo de fichas acumuladas (ráfaga permitida). */
    private final double capacity;
    /** Fichas disponibles; negativo si las respuestas a usuarios han dejado deuda. */
    private double tokens;
    /** Instante de la última reposición, en {@link System#nanoTime()}. */
    private long last = System.nanoTime();
    /** Los envíos en segundo plano se turnan de uno en uno (por orden de llegada) para comprobar si pueden salir. */
    private final ReentrantLock backgroundTurn = new ReentrantLock(true);

    /** Tarea que envía mensajes y puede fallar. */
    @FunctionalInterface
    interface Sending {
        /**
         * Hace los envíos.
         *
         * @throws Exception si falla algún envío
         */
        void run() throws Exception;
    }

    /**
     * Crea el limitador con el cubo lleno.
     *
     * @param perSecond envíos por segundo
     * @param capacity  envíos seguidos admitidos sin esperar (tamaño de la ráfaga)
     */
    SendLimiter(double perSecond, double capacity) {
        this.perSecond = perSecond;
        this.capacity = capacity;
        this.tokens = capacity;
    }

    /**
     * Ejecuta {@code sending} en segundo plano: sus envíos ceden el turno a las respuestas a los usuarios.
     *
     * @param sending envíos que se hacen en segundo plano
     * @throws Exception lo que lance {@code sending}
     */
    static void background(Sending sending) throws Exception {
        boolean previous = BACKGROUND.get();
        BACKGROUND.set(true);
        try {
            sending.run();
        } finally {
            BACKGROUND.set(previous);
        }
    }

    /**
     * Indica si un método de la Bot API cuenta para el límite global.
     *
     * @param method método de la Bot API
     * @return {@code true} si cuenta
     */
    static boolean counts(String method) {
        return LIMITED.contains(method);
    }

    /**
     * Espera, si hace falta, hasta que se pueda hacer la llamada.
     *
     * @param method método de la Bot API
     * @param fields parámetros de la llamada (un álbum cuenta como un mensaje por foto)
     * @return los mensajes que cuenta la llamada (0 si no cuenta para el límite)
     * @throws InterruptedException si se interrumpe la espera
     */
    int acquire(String method, Map<String, Object> fields) throws InterruptedException {
        if (!counts(method)) {
            return 0;
        }
        int cost = fields.get("media") instanceof List<?> media ? media.size() : 1;
        if (BACKGROUND.get()) {
            acquireInBackground(Math.min(cost, capacity));
        } else {
            long wait = reserve(cost);
            if (wait > 0) {
                Thread.sleep(Duration.ofNanos(wait));
            }
        }
        return cost;
    }

    /**
     * Reserva {@code n} fichas, aunque quede deuda, y devuelve los nanosegundos que hay que esperar para
     * usarlas.
     *
     * @param n fichas
     * @return la espera en nanosegundos (0 si se pueden usar ya)
     */
    private synchronized long reserve(double n) {
        refill();
        tokens -= n;
        return tokens >= 0 ? 0 : (long) (-tokens / perSecond * 1e9);
    }

    /**
     * Toma {@code n} fichas solo si las hay; si no, devuelve los nanosegundos que faltan para que las haya.
     *
     * @param n fichas
     * @return 0 si se han tomado; si no, la espera en nanosegundos
     */
    private synchronized long tryTake(double n) {
        refill();
        if (tokens >= n) {
            tokens -= n;
            return 0;
        }
        return (long) ((n - tokens) / perSecond * 1e9) + 1;
    }

    /** Repone las fichas del tiempo transcurrido desde la última reposición, sin pasar de la capacidad. */
    private void refill() {
        long now = System.nanoTime();
        tokens = Math.min(capacity, tokens + (now - last) * perSecond / 1e9);
        last = now;
    }

    /**
     * Espera su turno y a que sobren {@code n} fichas, sin adelantar nunca a una respuesta a un usuario.
     *
     * @param n fichas
     * @throws InterruptedException si se interrumpe la espera
     */
    private void acquireInBackground(double n) throws InterruptedException {
        backgroundTurn.lockInterruptibly();
        try {
            for (long wait; (wait = tryTake(n)) > 0; ) {
                Thread.sleep(Duration.ofNanos(Math.min(wait, MAX_BACKGROUND_POLL_NANOS)));
            }
        } finally {
            backgroundTurn.unlock();
        }
    }
}
