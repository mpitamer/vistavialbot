/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.domain.Incident;
import es.vistavial.domain.Roads;
import es.vistavial.ports.TrafficSource;
import es.vistavial.ports.UserRepository.Alarm;
import es.vistavial.ports.UserRepository;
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
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Comprueba periódicamente las alertas «Mi trayecto» y los avisos de incidencias graves en favoritos.
 *
 * <h2>Garantías de entrega</h2>
 * <ul>
 *   <li>Al revisar un minuto, sus alertas se guardan como <b>entregas pendientes</b> en la misma transacción que el
 *       último minuto revisado: si el bot se detiene entre una cosa y otra, al volver a arrancar se envían igualmente.
 *       Tras un reinicio también se recuperan los minutos en que estuvo parado (como mucho
 *       {@link #MAX_CATCH_UP_MINUTES}).</li>
 *   <li>Cada envío se registra como hecho <b>después</b> de que Telegram lo acepte. Si falla (red, límites de
 *       Telegram), se reintenta en las comprobaciones siguientes hasta {@link #MAX_ATTEMPTS} veces; una alerta pendiente
 *       desde hace más de {@link #PENDING_TTL} ya no se envía. Antes de cada intento se comprueba que la alerta siga
 *       existiendo.</li>
 *   <li>Una alerta consta de un resumen y de un álbum, y cada parte se registra por separado: si falla el álbum, el
 *       reintento no repite el resumen.</li>
 *   <li>Si Telegram recibe un envío pero la respuesta se pierde por la red, el bot no puede saber si llegó y lo trata
 *       como fallido: puede haber un duplicado, pero nunca una pérdida silenciosa.</li>
 *   <li>Los avisos de incidencias que fallan se reintentan en la comprobación siguiente, aunque no haya parte nuevo,
 *       mientras la incidencia siga activa.</li>
 *   <li>Si un usuario bloquea el bot, sus alertas y avisos se suspenden (no se borran) hasta que vuelva a escribir.</li>
 *   <li>Cambios de hora: en marzo, las alertas programadas en la hora que no existe (02:00–02:59) se envían al pasar
 *       a las 03:00; en octubre, las de la hora que se repite se envían solo la primera vez.</li>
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
    /** Antigüedad a partir de la cual una alerta pendiente ya no se envía (ya no serviría para salir de casa). */
    static final Duration PENDING_TTL = Duration.ofMinutes(30);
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
    /** Usuarios con un aviso de incidencias fallido, que se reintenta en la comprobación siguiente. */
    private final Set<Long> retryWarnings = ConcurrentHashMap.newKeySet();

    /** Resultado de un intento de entrega. */
    private enum Outcome {
        /** Telegram aceptó el envío. */
        DELIVERED,
        /** Falló, pero se volverá a intentar. */
        RETRY,
        /** Falló definitivamente (usuario que bloqueó el bot o intentos agotados). */
        GIVE_UP
    }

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
     * que se hayan saltado (equipo ocupado, suspendido o bot reiniciado). Después se envían las entregas pendientes y
     * los avisos de incidencias.
     */
    public synchronized void tick(ZonedDateTime now) {
        LocalDateTime minute = now.toLocalDateTime().truncatedTo(ChronoUnit.MINUTES);
        if (lastMinute == null) {
            lastMinute = users.state(LAST_MINUTE).map(LocalDateTime::parse).orElse(minute.minusMinutes(1));
        }
        LocalDateTime from = lastMinute;
        // El límite de recuperación se mide en tiempo real, no en hora local: al adelantar la hora en marzo, de 01:59 a
        // 03:00 pasan 2 minutos reales aunque la hora local avance 61, y las alertas de 02:00–02:59 deben enviarse.
        var elapsed = Duration.between(from.atZone(now.getZone()).toInstant(), now.toInstant());
        if (elapsed.toMinutes() > MAX_CATCH_UP_MINUTES) {
            from = minute.minusMinutes(MAX_CATCH_UP_MINUTES);
        }
        if (minute.isAfter(from)) {
            scanAlarms(from, minute, now.toEpochSecond());
            lastMinute = minute;
        }
        deliverPending(now.toEpochSecond());
        warnings(now.toInstant());
        if (lastPurge == null || now.toInstant().isAfter(lastPurge.plus(PURGE_EVERY))) {
            lastPurge = now.toInstant();
            users.purgeSent();
        }
    }

    /**
     * Registra como pendientes las alertas programadas en los minutos de {@code (from, to]} y guarda {@code to} como
     * último minuto revisado, todo en una transacción.
     */
    private void scanAlarms(LocalDateTime from, LocalDateTime to, long now) {
        var due = new HashSet<String>();
        for (LocalDateTime m = from.plusMinutes(1); !m.isAfter(to); m = m.plusMinutes(1)) {
            due.add(m.getDayOfWeek().getValue() + " " + m.format(HH_MM) + " " + m.toLocalDate());
        }
        var pending = new ArrayList<UserRepository.PendingAlarm>();
        for (Alarm alarm : users.alarms()) {
            for (String slot : due) {
                String[] parts = slot.split(" ");
                String key = "alarm:" + alarm.id() + ":" + parts[2];
                if (alarm.clock().equals(parts[1]) && alarm.days().indexOf(parts[0].charAt(0)) >= 0
                        && !users.wasSent(alarm.user(), key)) {
                    pending.add(new UserRepository.PendingAlarm(alarm.user(), key, alarm.id(), now));
                }
            }
        }
        users.addPendingAlarms(pending, LAST_MINUTE, to.toString());
    }

    /**
     * Encola las entregas pendientes que no estén ya en curso. Descarta las ya enviadas, las demasiado antiguas y las de
     * alertas que el usuario ha borrado mientras esperaban.
     */
    private void deliverPending(long now) {
        for (var p : users.pendingAlarms()) {
            String id = p.user() + "|" + p.key();
            var alarm = users.alarms(p.user()).stream().filter(a -> a.id() == p.alarm()).findFirst();
            if (users.wasSent(p.user(), p.key()) || now - p.created() > PENDING_TTL.toSeconds() || alarm.isEmpty()) {
                users.removePendingAlarm(p.user(), p.key());
                attempts.remove(id);
                continue;
            }
            String summary = p.key() + ":summary";
            boolean summarySent = users.wasSent(p.user(), summary);
            deliver(p.user(), List.of(p.key()),
                    () -> bot.deliverAlarm(alarm.get(), summarySent, () -> users.markSent(p.user(), summary)),
                    outcome -> {
                        if (outcome != Outcome.RETRY) {
                            users.removePendingAlarm(p.user(), p.key());
                        }
                    });
        }
    }

    /**
     * Envía avisos de nuevas incidencias graves (cortes, accidentes) en los favoritos de los usuarios suscritos.
     *
     * <p>Se calcula para todos cuando llega un parte nuevo que no tenga más de {@link #MAX_INCIDENT_AGE}, y en cada
     * comprobación para los usuarios cuyo último aviso falló. Cada incidencia se avisa una vez por nivel
     * ({@link Incident#warningLevel()}): si empeora, se vuelve a avisar. Cada mensaje muestra hasta
     * {@link #MAX_WARNINGS_PER_MESSAGE} fichas y resume el resto («… y N más»), que se dan igualmente por avisadas.
     */
    private void warnings(Instant now) {
        Instant updated = feeds.updated(TrafficSource.INCIDENTS);
        if (updated == null || updated.isBefore(now.minus(MAX_INCIDENT_AGE))) {
            return; // Sin parte reciente: no se avisa con información caducada.
        }
        List<Long> targets;
        if (updated.equals(lastWarnings)) {
            if (retryWarnings.isEmpty()) {
                return;
            }
            targets = List.copyOf(retryWarnings); // Mismo parte: solo los que fallaron.
        } else {
            targets = users.warningSubscribers();
        }
        retryWarnings.removeAll(targets);
        var severe = feeds.incidents().stream().filter(Incident::severe).toList();
        var subscribed = new HashSet<>(users.warningSubscribers());
        for (long user : targets) {
            if (subscribed.contains(user)) {
                warnUser(user, severe);
            }
        }
        // Solo se da el parte por revisado cuando se recorrieron todos los usuarios sin error.
        lastWarnings = updated;
    }

    /** Calcula y encola el aviso de un usuario con las incidencias graves que afectan a sus favoritos. */
    private void warnUser(long user, List<Incident> severe) {
        var favorites = users.favorites(user);
        var fresh = new ArrayList<Incident>();
        var escalated = new HashSet<String>();
        for (Incident i : severe) {
            if (favorites.stream().noneMatch(f -> BotController.affects(f, i))) {
                continue;
            }
            int notified = notifiedLevel(user, i);
            if (i.warningLevel() > notified && attempts.getOrDefault(user + "|" + warningKey(i), 0) < MAX_ATTEMPTS) {
                fresh.add(i);
                if (notified > 0) {
                    escalated.add(i.id()); // Ya se había avisado, pero ha empeorado.
                }
            }
        }
        if (fresh.isEmpty()) {
            return;
        }
        // Todas se registran como avisadas, también las que solo se resumen como «… y N más».
        var shown = List.copyOf(fresh.subList(0, Math.min(fresh.size(), MAX_WARNINGS_PER_MESSAGE)));
        int more = fresh.size() - shown.size();
        var keys = fresh.stream().map(AlertScheduler::warningKey).toList();
        boolean queued = deliver(user, keys, () -> bot.deliverWarning(user, shown, escalated, more), outcome -> {
            switch (outcome) {
                case RETRY -> retryWarnings.add(user);
                case GIVE_UP -> keys.forEach(k -> {
                    // Se desiste: se da por tratado para no reintentarlo indefinidamente.
                    users.markSent(user, k);
                    attempts.remove(user + "|" + k);
                });
                default -> {
                    // Entregado: ya se registró.
                }
            }
        });
        if (!queued) {
            // Alguna de estas incidencias ya se está avisando en otro envío (de un parte anterior). No se descarta el
            // resto: el usuario se vuelve a revisar en la comprobación siguiente, cuando aquel envío haya terminado, y
            // entonces el aviso y las claves registradas se calculan de nuevo con las que sigan pendientes.
            retryWarnings.add(user);
        }
    }

    /** Clave de envío del aviso de una incidencia en su nivel actual: {@code event:<id>:<nivel>}. */
    static String warningKey(Incident i) {
        return "event:" + i.id() + ":" + i.warningLevel();
    }

    /**
     * Nivel más alto de la incidencia del que ya se avisó al usuario (0 si nunca). Reconoce también las claves de
     * versiones anteriores, para no repetir avisos al actualizar el bot: {@code event:<situación>} (sin nivel, cuenta
     * como el máximo), {@code event:<situación>:<nivel>} y {@code event:<situación>:<carretera>:<nivel>}.
     */
    private int notifiedLevel(long user, Incident i) {
        String situation = i.id().contains("/") ? i.id().substring(0, i.id().indexOf('/')) : i.id();
        if (users.wasSent(user, "event:" + i.id()) || users.wasSent(user, "event:" + situation)) {
            return 3;
        }
        String road = Roads.key(i.road());
        for (int level = 3; level >= 1; level--) {
            if (users.wasSent(user, "event:" + i.id() + ":" + level)
                    || users.wasSent(user, "event:" + situation + ":" + level)
                    || users.wasSent(user, "event:" + situation + ":" + road + ":" + level)) {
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
     * <p>Se reservan <b>todas</b> sus claves mientras está en cola o enviándose: si alguna ya pertenece a otra entrega
     * en curso, esta no se encola (evita dos mensajes con la misma incidencia cuando dos partes la seleccionan en
     * distinto orden).
     *
     * @param keys    claves de envío que se registran al terminar (una por alerta o por incidencia avisada)
     * @param send    el envío
     * @param outcome recibe el resultado del intento
     * @return {@code false} si no se encoló porque alguna clave ya está en otra entrega en curso
     */
    private boolean deliver(long user, List<String> keys, Send send, Consumer<Outcome> outcome) {
        var ids = keys.stream().map(k -> user + "|" + k).toList();
        synchronized (inFlight) {
            if (ids.stream().anyMatch(inFlight::contains)) {
                return false; // Ya está en cola o enviándose.
            }
            inFlight.addAll(ids);
        }
        dispatcher.accept(user, () -> {
            try {
                send.run();
                keys.forEach(k -> users.markSent(user, k));
                ids.forEach(attempts::remove);
                outcome.accept(Outcome.DELIVERED);
            } catch (Exception e) {
                boolean blocked = failed(user, e);
                int n = 0;
                for (String id : ids) {
                    n = Math.max(n, attempts.merge(id, 1, Integer::sum));
                }
                if (blocked || n >= MAX_ATTEMPTS) {
                    ids.forEach(attempts::remove); // Se desiste: no se guardan contadores para siempre.
                    outcome.accept(Outcome.GIVE_UP);
                } else {
                    outcome.accept(Outcome.RETRY);
                }
            } finally {
                synchronized (inFlight) {
                    ids.forEach(inFlight::remove);
                }
            }
        });
        return true;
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
