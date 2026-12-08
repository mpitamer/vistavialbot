/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.application.MotionGuard;
import es.vistavial.ports.ImageProvider;
import es.vistavial.ports.TrafficSource;
import es.vistavial.ports.UserRepository;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;

/**
 * Pantallas del bot y servicios que comparten.
 * La conversación se reparte en grupos de pantallas, uno por cada parte del menú; cada grupo llega a los
 * demás a través de esta clase (por ejemplo, un favorito abre la ficha de su cámara con
 * {@code screens.cameras}).
 * {@link BotController} recibe las actualizaciones y decide qué pantalla mostrar.
 */
final class Screens {

    /** Envío de mensajes a Telegram. */
    final Messenger out;
    /** Datos de tráfico. */
    final TrafficSource feeds;
    /** Persistencia de usuarios. */
    final UserRepository users;
    /** Imágenes de las cámaras. */
    final ImageProvider images;
    /** Reloj (inyectable para las pruebas). */
    final Supplier<Instant> clock;
    /** Detector de movimiento (modo acompañante). */
    final MotionGuard motion;
    /** Estado de la conversación de cada usuario activo. */
    final ConcurrentMap<Long, Session> sessions;
    /** Nombre de usuario del bot en Telegram, que aparece en la ayuda. */
    volatile String botUsername = "vistavialbot";

    /** Menú principal, bienvenida, ayuda, estadísticas y modo acompañante. */
    final MenuScreens menu;
    /** Cámaras por carretera, ficha de cámara y álbumes. */
    final CameraScreens cameras;
    /** «Cerca de mí», paneles y rutas. */
    final NearbyScreens nearby;
    /** Listas de incidencias. */
    final IncidentScreens incidents;
    /** Accidentes y la cámara más próxima a cada uno. */
    final AccidentScreens accidents;
    /** Favoritos y grupos de favoritos. */
    final FavoriteScreens favorites;
    /** Alertas programadas y entrega de alertas y avisos. */
    final AlertScreens alerts;
    /** Ajustes. */
    final SettingsScreens settings;
    /** Todos los grupos, a los que {@link BotController} pregunta por turno quién atiende cada botón. */
    final List<ScreenGroup> groups;

    /**
     * Crea las pantallas sobre los servicios del bot.
     *
     * @param out      envío de mensajes a Telegram
     * @param feeds    datos de tráfico
     * @param users    persistencia de usuarios
     * @param images   imágenes de las cámaras
     * @param clock    reloj
     * @param motion   detector de movimiento
     * @param sessions estado de la conversación de cada usuario activo
     */
    Screens(Messenger out, TrafficSource feeds, UserRepository users, ImageProvider images, Supplier<Instant> clock,
            MotionGuard motion, ConcurrentMap<Long, Session> sessions) {
        this.out = out;
        this.feeds = feeds;
        this.users = users;
        this.images = images;
        this.clock = clock;
        this.motion = motion;
        this.sessions = sessions;
        this.menu = new MenuScreens(this);
        this.cameras = new CameraScreens(this);
        this.nearby = new NearbyScreens(this);
        this.incidents = new IncidentScreens(this);
        this.accidents = new AccidentScreens(this);
        this.favorites = new FavoriteScreens(this);
        this.alerts = new AlertScreens(this);
        this.settings = new SettingsScreens(this);
        this.groups = List.of(menu, cameras, nearby, incidents, accidents, favorites, alerts, settings);
    }
}
