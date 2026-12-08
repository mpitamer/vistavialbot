/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.application;

import es.vistavial.domain.GeoPoint;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Estima la velocidad de cada usuario a partir de las actualizaciones de su ubicación en tiempo real.
 *
 * <p>Si la velocidad entre dos muestras consecutivas del mismo mensaje supera {@link #SPEED_LIMIT_KMH}, el
 * usuario se considera en movimiento.
 * El bot no bloquea la información: pide al usuario que confirme que viaja como <b>acompañante</b> (no
 * conduce).
 * La confirmación dura mientras siga compartiendo esa misma ubicación en tiempo real; si empieza a compartir
 * otra, o la anterior caduca, se vuelve a pedir.
 */
public final class MotionGuard {

    /** Velocidad por encima de la cual se considera que el usuario se desplaza en un vehículo. */
    public static final double SPEED_LIMIT_KMH = 10;
    /** Valor de {@code live_period} con el que Telegram indica una ubicación en directo sin fin. */
    private static final long LIVE_PERIOD_FOREVER = 0x7FFFFFFF;

    /**
     * Última muestra de la ubicación en directo de un usuario.
     *
     * @param messageId mensaje de la ubicación en directo (identifica la sesión)
     * @param point     posición
     * @param time      instante de la muestra (segundos Unix)
     * @param expires   fin de la ubicación en directo (segundos Unix)
     * @param moving    la velocidad respecto a la muestra anterior superaba el límite
     * @param passenger el usuario confirmó que viaja como acompañante en esta sesión
     */
    private record Sample(long messageId, GeoPoint point, long time, long expires, boolean moving,
            boolean passenger) {
    }

    /** Última muestra de cada usuario con la ubicación en directo activa. */
    private final ConcurrentHashMap<Long, Sample> samples = new ConcurrentHashMap<>();

    /** Crea el detector sin ninguna muestra. */
    public MotionGuard() {
    }

    /**
     * Registra una muestra de ubicación en directo.
     *
     * @param user          usuario
     * @param messageId     mensaje de Telegram que contiene la ubicación en directo
     * @param point         posición
     * @param startedAt     inicio de la ubicación en directo (segundos Unix)
     * @param time          instante de esta muestra (segundos Unix)
     * @param livePeriodSec duración de la ubicación en directo en segundos ({@code 0x7FFFFFFF}: sin fin)
     */
    public void update(long user, long messageId, GeoPoint point, long startedAt, long time, long livePeriodSec) {
        samples.compute(user, (k, previous) -> {
            boolean sameSession = previous != null && previous.messageId == messageId;
            if (sameSession && time <= previous.time) {
                return previous;
            }
            boolean moving = sameSession && fastSince(previous, point, time);
            return new Sample(messageId, point, time, expiry(startedAt, livePeriodSec), moving,
                    sameSession && previous.passenger);
        });
    }

    /**
     * Indica si, desde la muestra anterior, el usuario ha ido más rápido que {@link #SPEED_LIMIT_KMH}.
     * Si la ubicación en directo anterior ya había terminado, no se compara.
     *
     * @param previous muestra anterior de la misma ubicación en directo
     * @param point    posición nueva
     * @param time     instante de la posición nueva (segundos Unix)
     * @return {@code true} si se desplaza
     */
    private static boolean fastSince(Sample previous, GeoPoint point, long time) {
        return previous.expires >= time && speedKmh(previous.point, point, time - previous.time) > SPEED_LIMIT_KMH;
    }

    /**
     * Fin de una ubicación en directo.
     *
     * @param startedAt     inicio (segundos Unix)
     * @param livePeriodSec duración en segundos ({@code 0x7FFFFFFF}: sin fin)
     * @return el fin en segundos Unix, o {@link Long#MAX_VALUE} si no termina
     */
    private static long expiry(long startedAt, long livePeriodSec) {
        return livePeriodSec >= LIVE_PERIOD_FOREVER ? Long.MAX_VALUE : startedAt + livePeriodSec;
    }

    /**
     * Velocidad media entre dos posiciones separadas {@code seconds} segundos, en km/h.
     *
     * @param a posición inicial
     * @param b posición final
     * @param seconds tiempo transcurrido en segundos
     * @return la velocidad en km/h (0 si no ha pasado tiempo)
     */
    static double speedKmh(GeoPoint a, GeoPoint b, long seconds) {
        return seconds <= 0 ? 0 : a.distanceKm(b) * 3600 / seconds;
    }

    /**
     * Muestra vigente del usuario; si su ubicación en directo ya terminó, la olvida y devuelve {@code null}.
     *
     * @param user identificador del usuario
     * @param now instante actual, en segundos Unix
     * @return la muestra, o {@code null} si no hay
     */
    private Sample current(long user, long now) {
        Sample s = samples.get(user);
        if (s != null && now >= s.expires) {
            samples.remove(user, s);
            return null;
        }
        return s;
    }

    /**
     * Indica si el usuario parece desplazarse en el instante {@code now} (segundos Unix).
     *
     * @param user identificador del usuario
     * @param now instante actual, en segundos Unix
     * @return {@code true} si está en movimiento
     */
    public boolean isMoving(long user, long now) {
        Sample s = current(user, now);
        return s != null && s.moving;
    }

    /**
     * Indica si el usuario confirmó que viaja como acompañante en la ubicación en directo actual.
     *
     * @param user identificador del usuario
     * @param now instante actual, en segundos Unix
     * @return {@code true} si lo confirmó
     */
    public boolean isPassenger(long user, long now) {
        Sample s = current(user, now);
        return s != null && s.passenger;
    }

    /**
     * {@code true} si el usuario se desplaza y aún no ha confirmado que viaja como acompañante.
     *
     * @param user identificador del usuario
     * @param now instante actual, en segundos Unix
     * @return {@code true} si hay que pedirle confirmación antes de mostrar imágenes
     */
    public boolean needsConsent(long user, long now) {
        Sample s = current(user, now);
        return s != null && s.moving && !s.passenger;
    }

    /**
     * Olvida las ubicaciones en directo que ya terminaron.
     *
     * @param now instante actual, en segundos Unix
     */
    public void purge(long now) {
        samples.values().removeIf(s -> now >= s.expires);
    }

    /**
     * Registra que el usuario viaja como acompañante hasta que termine la ubicación en directo actual.
     *
     * @param user identificador del usuario
     */
    public void confirmPassenger(long user) {
        samples.computeIfPresent(user, (k, s) ->
                new Sample(s.messageId, s.point, s.time, s.expires, s.moving, true));
    }
}
