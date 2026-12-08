/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.adapters.telegram.Messenger.Target;
import es.vistavial.ports.UserRepository.Preferences;

/**
 * Contexto de la actualización en curso: quién la envía, dónde se responde, sus preferencias y textos, y el
 * estado de su conversación.
 * Se crea al recibir cada mensaje o pulsación y lo reciben todas las pantallas.
 */
final class Ctx {
    /** Servicios compartidos del bot. */
    private final Screens screens;
    /** Usuario de Telegram. */
    final long user;
    /** Chat y mensaje de origen de la respuesta. */
    final Target target;
    /** Preferencias del usuario al empezar la acción. */
    final Preferences prefs;
    /** Textos en el idioma del usuario. */
    final Texts t;
    /** Formato de los mensajes para el usuario. */
    final Views v;
    /** Estado de la conversación del usuario. */
    final Session s;
    /** Consulta del botón pulsado, o {@code null} si la acción viene de un mensaje. */
    final String callbackId;
    /** Notificación breve que se mostrará sobre el botón pulsado. */
    String toast = "";
    /** La pulsación ya se confirmó a Telegram (las acciones lentas lo hacen al empezar). */
    boolean acked;
    /** Línea que se antepone al pie de la siguiente foto (p. ej. «No hay cámara en el PK 20…»). */
    String note = "";

    /**
     * Crea el contexto y marca la sesión del usuario como activa.
     *
     * @param screens    servicios compartidos del bot
     * @param user       usuario de Telegram
     * @param target     chat y, si la acción viene de un botón, mensaje que lo contiene
     * @param prefs      preferencias del usuario
     * @param callbackId consulta del botón pulsado (para responder con una notificación breve), o
     * {@code null}
     */
    Ctx(Screens screens, long user, Target target, Preferences prefs, String callbackId) {
        this.screens = screens;
        this.user = user;
        this.target = target;
        this.prefs = prefs;
        this.t = Texts.of(prefs.language());
        this.v = new Views(t, screens.clock.get(), prefs.plainText());
        this.s = screens.sessions.computeIfAbsent(user, k -> new Session());
        this.s.seen = screens.clock.get().getEpochSecond();
        this.callbackId = callbackId;
    }

    /**
     * Contexto para el mismo usuario y destino con las preferencias recién leídas, para redibujar una
     * pantalla después de cambiarlas.
     *
     * @return el nuevo contexto
     */
    Ctx reloaded() {
        return new Ctx(screens, user, target, screens.users.preferences(user), null);
    }

    /**
     * El usuario se desplaza y no ha confirmado que viaja como acompañante.
     *
     * @return {@code true} si hay que pedirle confirmación antes de mostrar imágenes
     */
    boolean needsConsent() {
        return screens.motion.needsConsent(user, screens.clock.get().getEpochSecond());
    }

    /**
     * Confirma la pulsación a Telegram en este momento, con {@code text} como notificación breve (puede estar
     * vacío).
     * Las acciones que descargan varias imágenes lo hacen al empezar: si esperasen a terminar, el botón se
     * quedaría «cargando» y Telegram descartaría la respuesta pasados unos segundos.
     *
     * @param text notificación breve, o cadena vacía
     */
    void ackNow(String text) {
        if (!acked && callbackId != null) {
            screens.out.toast(callbackId, text, prefs.plainText());
            acked = true;
        }
    }

    /**
     * El usuario confirmó que viaja como acompañante en su ubicación en directo actual.
     *
     * @return {@code true} si lo confirmó
     */
    boolean passenger() {
        return screens.motion.isPassenger(user, screens.clock.get().getEpochSecond());
    }

    /**
     * Marca de la opción elegida.
     * En lectura simplificada los emojis se eliminan, así que se usa «✓», que no es un emoji y los lectores
     * de pantalla leen como «marca de verificación».
     *
     * @param on {@code true} si la opción está elegida
     * @return la marca seguida de un espacio («✓ » o «✅ »), o cadena vacía si no está elegida
     */
    String mark(boolean on) {
        return on ? (prefs.plainText() ? "✓ " : "✅ ") : "";
    }
}
