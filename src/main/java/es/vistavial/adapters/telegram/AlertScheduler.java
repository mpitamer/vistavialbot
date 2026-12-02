/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.domain.Incident;
import es.vistavial.ports.TrafficSource;
import es.vistavial.ports.UserRepository;
import es.vistavial.ports.UserRepository.Alarm;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Comprueba periódicamente las alertas «Mi trayecto» y los avisos de incidencias graves en favoritos.
 *
 * <h2>Garantías de entrega</h2>
 * <ul>
 *   <li>Cada envío se registra en la base de datos <b>después</b> de que Telegram lo acepte, para no repetirlo tras un
 *       reinicio. Si falla (red, límites de Telegram), se reintenta hasta {@link #MAX_ATTEMPTS} veces.</li>
 *   <li>Una alerta consta de un resumen y de un álbum. Si falla el álbum, el reintento repite el resumen: se prefiere
 *       un posible duplicado a perder la alerta.</li>
 *   <li>El último minuto revisado se guarda en la base de datos: tras un reinicio se recuperan las alertas de los
 *       minutos en que el bot estuvo parado (como mucho {@link #MAX_CATCH_UP_MINUTES}).</li>
 *   <li>Si un usuario bloquea el bot, sus alertas y avisos se suspenden (no se borran) hasta que vuelva a escribir.</li>
 * </ul>
 */
public final class AlertScheduler implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(AlertScheduler.class);
    /** Formato de las horas de las alertas. */
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
    /** Si el parte de incidencias es más antiguo, no se envían avisos para no notificar información caducada. */
    static final Duration MAX_INCIDENT_AGE = Duration.ofMinutes(15);
    /** Incidencias como máximo por aviso, para que el mensaje siga siendo legible. */
    private static final int MAX_WARNINGS_PER_MESSAGE = 4;

    /** Como mucho se recuperan los minutos de los últimos 10 min (por ejemplo, tras suspender el equipo). */
    static final int MAX_CATCH_UP_MINUTES = 10;
    /** Intentos de entrega de una alerta o aviso antes de desistir. */
    static final int MAX_ATTEMPTS = 3;
    /** Clave del último minuto revisado en {@link UserRepository#state(String)}. */
    static final String LAST_MINUTE = "alerts.lastMinute";
    /** Intervalo de la limpieza del registro de envíos. */
    private static final Duration PURGE_EVERY = Duration.ofHours(6);

    private final UserRepository users;
    private final TrafficSource feeds;
    private final BotController bot;
    private final Supplier<Instant> clock;
    /** Ejecuta cada entrega en el carril de su usuario. */
    private final BiConsumer<Long, Runnable> dispatcher;
    /** Temporizador de las comprobaciones periódicas. */
    private final ScheduledExecutorService timer =
            Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("alerts").factory());
    /** Último minuto cuyas alertas ya se revisaron. */
    private LocalDateTime lastMinute;
    /** Parte de incidencias con el que se calcularon los últimos avisos (solo se repite cuando llega uno nuevo). */
    private Instant lastWarnings;
    /** Última limpieza del registro de envíos. */
    private Instant lastPurge;
    /** Entregas en cola o en curso («usuario|clave»), para no encolar dos veces la misma. */
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    /** Intentos fallidos por entrega («usuario|clave»). */
    private final Map<String, Integer> attempts = new ConcurrentHashMap<>();
    /** Alertas cuyo envío falló y se reintentarán en la siguiente comprobación, por «usuario|clave». */
    private final Map<String, Alarm> pendingAlarms = new ConcurrentHashMap<>();

    /** Crea el programador; cada entrega se ejecuta en el carril de su usuario del {@link BotController}. */
    public AlertScheduler(UserRepository users, TrafficSource feeds, BotController bot, Supplier<Instant> clock) {
        this(users, feeds, bot, clock, bot::submit);
    }

    /**
     * @param dispatcher ejecuta cada entrega en el carril de su usuario, para que muchas alertas a la misma hora se
     *                   envíen en paralelo sin retrasar la revisión del minuto siguiente
     */
    AlertScheduler(UserRepository users, TrafficSource feeds, BotController bot, Supplier<Instant> clock,
            BiConsumer<Long, Runnable> dispatcher) {
        this.users = users;
        this.feeds = feeds;
        this.bot = bot;
        this.clock = clock;
        this.dispatcher = dispatcher;
    }

    /** Empieza las comprobaciones periódicas: la primera a los 5 s y después cada 15 s. */
    public void start() {
        timer.scheduleWithFixedDelay(() -> {
            try {
                tick(clock.get().atZone(Texts.MADRID));
            } catch (Exception e) {
                log.warn("Error al comprobar las alertas: {}", e.toString());
            }
        }, 5, 15, TimeUnit.SECONDS);
    }

    /**
     * Ejecuta una comprobación para el instante indicado (público para las pruebas).
     *
     * <p>Se revisa cada minuto una sola vez, aunque la comprobación se ejecute cada 15 s, y se recuperan los minutos
     * que se hayan saltado (equipo ocupado, suspendido o bot reiniciado), de modo que ninguna alerta se pierde ni se
     * repite. El minuto revisado solo avanza cuando se terminaron de encolar sus alertas.
     */
    public synchronized void tick(ZonedDateTime now) {
        LocalDateTime minute = now.toLocalDateTime().truncatedTo(ChronoUnit.MINUTES);
        // Primero se reintentan las entregas fallidas en comprobaciones anteriores (no las de esta misma).
        pendingAlarms.forEach((id, alarm) -> deliverAlarm(alarm, id.substring(id.indexOf('|') + 1)));
        if (lastMinute == null) {
            lastMinute = users.state(LAST_MINUTE).map(LocalDateTime::parse).orElse(minute.minusMinutes(1));
        }
        LocalDateTime from = lastMinute;
        if (from.isBefore(minute.minusMinutes(MAX_CATCH_UP_MINUTES))) {
            from = minute.minusMinutes(MAX_CATCH_UP_MINUTES);
        }
        if (minute.isAfter(from)) {
            alarms(from, minute);
            lastMinute = minute;
            users.saveState(LAST_MINUTE, minute.toString());
        }
        warnings(now.toInstant());
        if (lastPurge == null || now.toInstant().isAfter(lastPurge.plus(PURGE_EVERY))) {
            lastPurge = now.toInstant();
            users.purgeSent();
        }
    }

    /** Encola las alertas programadas en los minutos de {@code (from, to]}. */
    private void alarms(LocalDateTime from, LocalDateTime to) {
        var due = new HashSet<String>();
        for (LocalDateTime m = from.plusMinutes(1); !m.isAfter(to); m = m.plusMinutes(1)) {
            due.add(m.getDayOfWeek().getValue() + " " + m.format(HH_MM) + " " + m.toLocalDate());
        }
        for (Alarm alarm : users.alarms()) {
            for (String slot : due) {
                String[] parts = slot.split(" ");
                if (alarm.clock().equals(parts[1]) && alarm.days().indexOf(parts[0].charAt(0)) >= 0) {
                    deliverAlarm(alarm, "alarm:" + alarm.id() + ":" + parts[2]);
                }
            }
        }
    }

    /** Encola la entrega de una alerta si no se envió ya; si falla, queda pendiente para reintentarla. */
    private void deliverAlarm(Alarm alarm, String key) {
        String id = alarm.user() + "|" + key;
        if (users.wasSent(alarm.user(), key)) {
            pendingAlarms.remove(id);
            return;
        }
        deliver(alarm.user(), List.of(key), () -> bot.deliverAlarm(alarm),
                retry -> {
                    if (retry) {
                        pendingAlarms.put(id, alarm);
                    } else {
                        pendingAlarms.remove(id);
                    }
                });
    }

    /**
     * Envía avisos de nuevas incidencias graves (cortes, accidentes) en los favoritos de los usuarios suscritos.
     *
     * <p>Solo se calcula cuando llega un parte nuevo y si no tiene más de {@link #MAX_INCIDENT_AGE}. Cada incidencia se
     * avisa una vez por nivel ({@link Incident#warningLevel()}): si empeora, se vuelve a avisar. Cada mensaje muestra
     * hasta {@link #MAX_WARNINGS_PER_MESSAGE} fichas y resume el resto («… y N más»), que se dan igualmente por
     * avisadas. Un aviso que no se pudo enviar se reintenta con el parte siguiente, si la incidencia sigue activa.
     */
    private void warnings(Instant now) {
        Instant updated = feeds.updated(TrafficSource.INCIDENTS);
        if (updated == null || updated.isBefore(now.minus(MAX_INCIDENT_AGE)) || updated.equals(lastWarnings)) {
            return; // Sin parte reciente, o este parte ya se revisó.
        }
        var severe = feeds.incidents().stream().filter(Incident::severe).toList();
        for (long user : users.warningSubscribers()) {
            var favorites = users.favorites(user);
            var fresh = new ArrayList<Incident>();
            var escalated = new HashSet<String>();
            for (Incident i : severe) {
                if (favorites.stream().noneMatch(f -> BotController.affects(f, i))) {
                    continue;
                }
                int notified = notifiedLevel(user, i);
                if (i.warningLevel() > notified
                        && attempts.getOrDefault(user + "|" + warningKey(i), 0) < MAX_ATTEMPTS) {
                    fresh.add(i);
                    if (notified > 0) {
                        escalated.add(i.id()); // Ya se había avisado, pero ha empeorado.
                    }
                }
            }
            if (!fresh.isEmpty()) {
                // Todas se registran como avisadas, también las que solo se resumen como «… y N más».
                var shown = List.copyOf(fresh.subList(0, Math.min(fresh.size(), MAX_WARNINGS_PER_MESSAGE)));
                int more = fresh.size() - shown.size();
                deliver(user, fresh.stream().map(AlertScheduler::warningKey).toList(),
                        () -> bot.deliverWarning(user, shown, escalated, more), retry -> { });
            }
        }
        // Solo se da el parte por revisado cuando se recorrieron todos los suscriptores sin error.
        lastWarnings = updated;
    }

    /** Clave de envío del aviso de una incidencia en su nivel actual: {@code event:<id>:<nivel>}. */
    static String warningKey(Incident i) {
        return "event:" + i.id() + ":" + i.warningLevel();
    }

    /**
     * Nivel más alto de la incidencia del que ya se avisó al usuario (0 si nunca). Los avisos registrados antes de
     * distinguir niveles ({@code event:<id>}) cuentan como el nivel máximo, para no repetirlos.
     */
    private int notifiedLevel(long user, Incident i) {
        if (users.wasSent(user, "event:" + i.id())) {
            return 3;
        }
        for (int level = 3; level >= 1; level--) {
            if (users.wasSent(user, "event:" + i.id() + ":" + level)) {
                return level;
            }
        }
        return 0;
    }

    /** Envío que puede fallar. */
    @FunctionalInterface
    private interface Send {
        void run() throws Exception;
    }

    /**
     * Encola una entrega en el carril del usuario y la registra como enviada solo si Telegram la acepta.
     *
     * @param keys    claves de envío que se registran al terminar (una por alerta o por incidencia avisada)
     * @param send    el envío
     * @param outcome recibe {@code true} si hay que reintentar y {@code false} si terminó (con éxito o desistiendo)
     */
    private void deliver(long user, List<String> keys, Send send, java.util.function.Consumer<Boolean> outcome) {
        String first = user + "|" + keys.getFirst();
        if (!inFlight.add(first)) {
            return; // Ya está en cola o enviándose.
        }
        dispatcher.accept(user, () -> {
            try {
                send.run();
                keys.forEach(k -> {
                    users.markSent(user, k);
                    attempts.remove(user + "|" + k);
                });
                outcome.accept(false);
            } catch (Exception e) {
                boolean blocked = failed(user, e);
                int n = 0;
                for (String k : keys) {
                    n = Math.max(n, attempts.merge(user + "|" + k, 1, Integer::sum));
                }
                outcome.accept(!blocked && n < MAX_ATTEMPTS);
            } finally {
                inFlight.remove(first);
            }
        });
    }

    /**
     * Trata un envío fallido. Si el usuario bloqueó el bot o borró su cuenta (Telegram responde 403), se suspenden sus
     * alertas y avisos sin borrarlos: se reanudan cuando vuelva a escribir al bot. El resto de errores (red, límites de
     * Telegram) se registran y se reintentan.
     *
     * @return {@code true} si el usuario bloqueó el bot (no tiene sentido reintentar)
     */
    private boolean failed(long user, Exception e) {
        if (e instanceof TelegramClient.TelegramException t && t.code() == 403) {
            users.setBlocked(user, true);
            log.info("Un usuario ha bloqueado el bot: se suspenden sus alertas y avisos hasta que vuelva a escribir.");
            return true;
        }
        log.warn("No se pudo entregar una alerta o aviso: {}", e.toString());
        return false;
    }

    @Override
    public void close() {
        timer.shutdownNow();
    }
}
