/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.application.CameraCatalog;
import es.vistavial.domain.Direction;
import es.vistavial.domain.Incident;
import es.vistavial.domain.Roads;
import es.vistavial.ports.TrafficSource;
import es.vistavial.ports.UserRepository.Alarm;
import es.vistavial.ports.UserRepository.Favorite;
import es.vistavial.ports.UserRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Comprueba periódicamente las alertas «Mi trayecto» y los avisos de incidencias graves en favoritos.
 *
 * <h2>Garantías de entrega</h2>
 * <ul>
 * <li>Al revisar un minuto, sus alertas se guardan como <b>entregas pendientes</b> en la misma transacción
 * que el último minuto revisado: si el bot se detiene entre una cosa y otra, al volver a arrancar se envían
 * igualmente.
 * Tras un reinicio también se recuperan los minutos en que estuvo parado (como mucho
 * {@link #MAX_CATCH_UP_MINUTES}).</li>
 * <li>Cada envío se registra como hecho <b>después</b> de que Telegram lo acepte.
 * Si falla (red, límites de Telegram), se reintenta en las comprobaciones siguientes hasta
 * {@link #MAX_ATTEMPTS} veces; una alerta pendiente desde hace más de {@link #PENDING_TTL} ya no se envía.
 * Justo antes de cada envío (después de esperar turno) se comprueba otra vez que la alerta siga existiendo y
 * no haya caducado.</li>
 * <li>Una alerta consta de un resumen y de un álbum, y cada parte se registra por separado: si falla el
 * álbum, el reintento no repite el resumen.</li>
 * <li>Si Telegram recibe un envío pero la respuesta se pierde por la red, el bot no puede saber si llegó y lo
 * trata como fallido: puede haber un duplicado, pero nunca una pérdida silenciosa.</li>
 * <li>Los avisos de incidencias que fallan se reintentan en la comprobación siguiente, aunque no haya parte
 * nuevo, mientras la incidencia siga activa.</li>
 * <li>Si un usuario bloquea el bot, sus alertas y avisos se suspenden (no se borran) hasta que vuelva a
 * escribir.</li>
 * <li>Cambios de hora: en marzo, las alertas programadas en la hora que no existe (02:00–02:59) se envían al
 * pasar a las 03:00; en octubre, las de la hora que se repite se envían solo la primera vez.</li>
 * </ul>
 */
public final class AlertScheduler implements AutoCloseable {

    /** Registro de la clase. */
    private static final Logger log = LoggerFactory.getLogger(AlertScheduler.class);
    /** Formato de las horas de las alertas. */
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
    /** Si el parte de incidencias es más antiguo, no se envían avisos para no notificar información caducada. */
    static final Duration MAX_INCIDENT_AGE = Duration.ofMinutes(15);
    /** Incidencias como máximo por aviso, para que el mensaje siga siendo legible. */
    private static final int MAX_WARNINGS_PER_MESSAGE = 4;
    /**
     * Mensajes de aviso por usuario cada {@link #WARNING_WINDOW}.
     * Con un parte manipulado o erróneo, que publicara incidencias nuevas sin parar, el bot no debe
     * convertirse
     * en una fuente de mensajes no deseados.
     */
    static final int MAX_WARNING_MESSAGES = 6;
    /** Periodo en el que se cuentan los {@link #MAX_WARNING_MESSAGES}. */
    static final Duration WARNING_WINDOW = Duration.ofHours(1);
    /**
     * Clave de {@link UserRepository#state(String)} que vale {@code true} mientras un administrador pausa los
     * avisos.
     */
    static final String WARNINGS_PAUSED = "alerts.warningsPaused";

    /** Como mucho se recuperan los minutos de los últimos 10 min (por ejemplo, tras suspender el equipo). */
    static final int MAX_CATCH_UP_MINUTES = 10;
    /**
     * Retroceso del reloj a partir del cual el último minuto revisado se da por erróneo y se sigue desde la
     * hora actual (si no, no se revisaría ninguna alerta hasta volver a alcanzarlo).
     * Es mayor que la hora repetida de octubre, en la que sí hay que esperar para no enviar dos veces las
     * alertas de esa hora.
     */
    static final Duration MAX_CLOCK_BACK = Duration.ofHours(2);
    /** Intentos de entrega de una alerta o aviso antes de desistir. */
    static final int MAX_ATTEMPTS = 3;
    /** Clave del último minuto revisado en {@link UserRepository#state(String)}. */
    static final String LAST_MINUTE = "alerts.lastMinute";
    /** Antigüedad a partir de la cual una alerta pendiente ya no se envía (ya no serviría para salir de casa). */
    static final Duration PENDING_TTL = Duration.ofMinutes(30);
    /** Intervalo de la limpieza del registro de envíos. */
    private static final Duration PURGE_EVERY = Duration.ofHours(6);

    /** Alertas, avisos enviados y entregas pendientes. */
    private final UserRepository users;
    /** Parte de incidencias y catálogo de cámaras. */
    private final TrafficSource feeds;
    /** Bot que compone y envía cada alerta y aviso. */
    private final BotController bot;
    /** Reloj real, para comprobar la vigencia de una alerta justo antes de enviarla. */
    private final Supplier<Instant> clock;
    /** Ejecuta cada entrega en el carril de su usuario. */
    private final BiConsumer<Long, Runnable> dispatcher;
    /** Temporizador de las comprobaciones periódicas. */
    private final ScheduledExecutorService timer =
            Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("alerts").factory());
    /** Último minuto cuyas alertas ya se revisaron. */
    private LocalDateTime lastMinute;
    /** Revisión del parte con la que se calcularon los últimos avisos (solo se repite cuando cambia), o -1. */
    private long lastWarnings = -1;
    /** Última limpieza del registro de envíos. */
    private Instant lastPurge;
    /** Entregas en cola o en curso («usuario|clave»), para no encolar dos veces la misma. */
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    /** Intentos fallidos por entrega («usuario|clave»). */
    private final Map<String, Integer> attempts = new ConcurrentHashMap<>();
    /** Usuarios con un aviso de incidencias fallido, que se reintenta en la comprobación siguiente. */
    private final Set<Long> retryWarnings = ConcurrentHashMap.newKeySet();
    /** Instantes de los avisos entregados a cada usuario en la última {@link #WARNING_WINDOW}. */
    private final Map<Long, List<Instant>> recentWarnings = new ConcurrentHashMap<>();
    /** Entregas de alertas y avisos que se preparan y envían a la vez, como máximo. */
    static final int MAX_PARALLEL_DELIVERIES = 16;
    /**
     * Espera máxima de una alerta a que se lean por primera vez las cámaras (al arrancar); después se envía
     * lo
     * que haya.
     */
    static final Duration CAMERA_WAIT = Duration.ofMinutes(5);
    /** Turnos de entrega: un permiso por entrega en curso, repartidos por orden de llegada. */
    private final Semaphore deliveries = new Semaphore(MAX_PARALLEL_DELIVERIES, true);
    /** Hilos que esperan turno de entrega, para despertarlos al cerrar. */
    private final Set<Thread> waiting = ConcurrentHashMap.newKeySet();
    /** El planificador se ha cerrado: no se encola nada más. */
    private volatile boolean closed;

    /** Resultado de un intento de entrega. */
    private enum Outcome {
        /** Telegram aceptó el envío. */
        DELIVERED,
        /** Falló, pero se volverá a intentar. */
        RETRY,
        /** Falló definitivamente (usuario que bloqueó el bot o intentos agotados). */
        GIVE_UP,
        /** Aún no se puede enviar (faltan por leer las cámaras): se deja pendiente sin gastar intentos. */
        POSTPONED,
        /** Ya no procedía al llegarle el turno (alerta borrada o caducada): no se envió ni se reintenta. */
        CANCELLED
    }

    /** Lo lanza un envío que, al llegarle el turno, ya no procede. */
    private static final class Postponed extends Exception {
        /** Crea la excepción sin traza: es un aviso de control, no un error. */
        Postponed() {
            super(null, null, false, false);
        }
    }

    /** La entrega se cancela antes de enviar nada: ni se reintenta ni se da por entregada. */
    private static final class Cancelled extends Exception {
        /** Crea la excepción sin traza: es un aviso de control, no un error. */
        Cancelled() {
            super(null, null, false, false);
        }
    }

    /**
     * Crea el programador; cada entrega se ejecuta en el carril de su usuario del {@link BotController}.
     *
     * @param users repositorio de usuarios
     * @param feeds fuentes de tráfico
     * @param bot bot que compone y envía los mensajes
     * @param clock reloj
     */
    public AlertScheduler(UserRepository users, TrafficSource feeds, BotController bot, Supplier<Instant> clock) {
        this(users, feeds, bot, clock, bot::submit);
    }

    /**
     * Crea el programador con un repartidor de entregas propio (las pruebas ejecutan cada entrega en el acto
     * o la retienen).
     *
     * @param users repositorio de usuarios
     * @param feeds fuentes de tráfico
     * @param bot bot que compone y envía los mensajes
     * @param clock reloj
     * @param dispatcher ejecuta cada entrega en el carril de su usuario, para que muchas alertas a la misma
     * hora se envíen en paralelo sin retrasar la revisión del minuto siguiente
     */
    AlertScheduler(UserRepository users, TrafficSource feeds, BotController bot, Supplier<Instant> clock,
            BiConsumer<Long, Runnable> dispatcher) {
        this.users = users;
        this.feeds = feeds;
        this.bot = bot;
        this.clock = clock;
        this.dispatcher = dispatcher;
    }

    /** Empieza las comprobaciones periódicas: la primera a los 5 s y cada una 15 s después de acabar la anterior. */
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
     * <p>Se revisa cada minuto una sola vez, aunque la comprobación se ejecute cada 15 s, y se recuperan los
     * minutos que se hayan saltado (equipo ocupado, suspendido o bot reiniciado), como mucho los
     * {@link #MAX_CATCH_UP_MINUTES} últimos.
     * Si el reloj retrocede más de {@link #MAX_CLOCK_BACK}, se sigue desde el minuto actual.
     * Después se envían las entregas pendientes y los avisos de incidencias, y cada 6 h se purga el registro
     * de envíos.
     *
     * @param now instante de la comprobación, en hora de Madrid
     */
    public synchronized void tick(ZonedDateTime now) {
        LocalDateTime minute = now.toLocalDateTime().truncatedTo(ChronoUnit.MINUTES);
        if (lastMinute == null) {
            lastMinute = users.state(LAST_MINUTE).map(LocalDateTime::parse).orElse(minute.minusMinutes(1));
        }
        LocalDateTime from = lastMinute;
        // El límite de recuperación se mide en tiempo real, no en hora local: al adelantar la hora en marzo,
        // de 01:59 a
        // 03:00 pasan 2 minutos reales aunque la hora local avance 61, y las alertas de 02:00–02:59 deben
        // enviarse.
        var elapsed = Duration.between(from.atZone(now.getZone()).toInstant(), now.toInstant());
        if (elapsed.toMinutes() > MAX_CATCH_UP_MINUTES) {
            from = minute.minusMinutes(MAX_CATCH_UP_MINUTES);
        } else if (elapsed.isNegative() && elapsed.abs().compareTo(MAX_CLOCK_BACK) > 0) {
            from = minute.minusMinutes(1);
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
     * Registra como pendientes las alertas programadas en los minutos de {@code (from, to]} y guarda
     * {@code to} como último minuto revisado, todo en una transacción.
     *
     * @param from último minuto ya revisado (excluido)
     * @param to minuto actual (incluido)
     * @param now instante actual, en segundos Unix (fecha de creación de las entregas)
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
     * Encola las entregas pendientes que no estén ya en curso.
     * Descarta las ya enviadas, las demasiado antiguas y las de alertas que el usuario ha borrado mientras
     * esperaban.
     *
     * @param now instante actual, en segundos Unix
     */
    private void deliverPending(long now) {
        for (var p : users.pendingAlarms()) {
            String id = p.user() + "|" + p.key();
            if (inFlight.contains(id)) {
                continue; // Ya está en cola o enviándose: no hace falta volver a consultar nada.
            }
            var alarm = users.alarms(p.user()).stream().filter(a -> a.id() == p.alarm()).findFirst();
            if (users.wasSent(p.user(), p.key()) || now - p.created() > PENDING_TTL.toSeconds() || alarm.isEmpty()) {
                users.removePendingAlarm(p.user(), p.key());
                attempts.remove(id);
                continue;
            }
            String summary = p.key() + ":summary";
            deliver(p.user(), List.of(p.key()), () -> {
                // Se vuelve a comprobar con el turno ya conseguido: el usuario pudo borrarla, bloquear el bot
                // o perder el permiso mientras esperaba.
                var current = users.alarms(p.user()).stream().filter(a -> a.id() == p.alarm()).findFirst();
                if (current.isEmpty() || clock.get().getEpochSecond() - p.created() > PENDING_TTL.toSeconds()
                        || users.isBlocked(p.user()) || !bot.mayUse(p.user())) {
                    throw new Cancelled(); // Ni se envía ni se da por entregada.
                }
                if (clock.get().getEpochSecond() - p.created() < CAMERA_WAIT.toSeconds()
                        && !feeds.pendingCameraSources().isEmpty() && missingCameras(current.get())) {
                    throw new Postponed(); // Recién arrancado: faltan cámaras porque aún no se han leído.
                }
                bot.deliverAlarm(current.get(), users.wasSent(p.user(), summary),
                        () -> users.markSent(p.user(), summary));
            }, outcome -> {
                if (outcome != Outcome.RETRY && outcome != Outcome.POSTPONED) {
                    users.removePendingAlarm(p.user(), p.key());
                }
            });
        }
    }

    /**
     * Envía avisos de nuevas incidencias graves (cortes, accidentes) en los favoritos de los usuarios
     * suscritos.
     *
     * <p>Se calcula para todos cada vez que cambia el parte (de cualquier fuente:
     * {@link TrafficSource#incidentsRevision()}) y, en cada comprobación, para los usuarios cuyo último aviso
     * falló.
     * Solo cuentan las incidencias de datos actuales ({@link TrafficSource#currentIncidents}, con
     * {@link #MAX_INCIDENT_AGE}): no se avisa con información caducada.
     * Cada incidencia se avisa una vez por nivel ({@link Incident#warningLevel()}), también si la publican
     * dos fuentes ({@link TrafficSource#sameAs}): si empeora, se vuelve a avisar.
     * Cada mensaje muestra hasta {@link #MAX_WARNINGS_PER_MESSAGE} fichas y resume el resto («… y N más»),
     * que se dan igualmente por avisadas.
     * Mientras un administrador los tenga en pausa ({@link #WARNINGS_PAUSED}) no se envía ninguno; al
     * reanudarlos se avisa de lo que siga vigente.
     *
     * @param now instante actual
     */
    private void warnings(Instant now) {
        if (warningsPaused(users)) {
            return;
        }
        long revision = feeds.incidentsRevision();
        boolean newReport = revision != lastWarnings;
        if (!newReport && retryWarnings.isEmpty()) {
            return;
        }
        // Una sola consulta con los favoritos de todos los suscritos (los que no están ya no reciben avisos).
        var favorites = users.warningFavorites();
        Collection<Long> targets;
        if (newReport) {
            retryWarnings.clear(); // Se revisa a todos.
            targets = favorites.keySet();
        } else {
            targets = List.copyOf(retryWarnings); // Mismo parte: solo los que fallaron.
            retryWarnings.removeAll(targets);
        }
        var severe = new SevereIncidents(feeds.currentIncidents(now, MAX_INCIDENT_AGE).stream()
                .filter(Incident::severe).toList());
        if (newReport) {
            forgetVanishedWarnings(severe.all);
        }
        if (!severe.isEmpty()) {
            var cameras = feeds.cameras();
            targets.stream().filter(favorites::containsKey)
                    .forEach(user -> warnUser(user, favorites.get(user), severe, cameras));
        }
        // Solo se da el parte por revisado cuando se recorrieron todos los usuarios sin error.
        lastWarnings = revision;
    }

    /**
     * Indica si un administrador ha dejado en pausa los avisos de incidencias.
     *
     * @param users repositorio en el que se guarda la pausa, para que sobreviva a un reinicio
     * @return {@code true} si están en pausa
     */
    static boolean warningsPaused(UserRepository users) {
        return users.state(WARNINGS_PAUSED).filter("true"::equals).isPresent();
    }

    /**
     * Indica si el usuario ya ha recibido los avisos que se admiten en la última {@link #WARNING_WINDOW}.
     *
     * @param user identificador de Telegram del usuario
     * @return {@code true} si hay que esperar para enviarle otro
     */
    private boolean warnedEnough(long user) {
        Instant since = clock.get().minus(WARNING_WINDOW);
        var recent = recentWarnings.computeIfPresent(user, (u, sent) -> {
            var kept = sent.stream().filter(at -> at.isAfter(since)).toList();
            return kept.isEmpty() ? null : kept;
        });
        return recent != null && recent.size() >= MAX_WARNING_MESSAGES;
    }

    /**
     * Indica si falta en el catálogo alguna cámara de la alerta: una cámara favorita que no está o un tramo
     * sin
     * ninguna.
     *
     * @param alarm alerta
     * @return {@code true} si falta alguna
     */
    private boolean missingCameras(Alarm alarm) {
        var catalog = feeds.cameras();
        return users.favorites(alarm.user()).stream().filter(f -> alarm.favorites().contains(f.id()))
                .anyMatch(f -> f.isSegment() ? catalog.range(f.road(), f.lo(), f.hi(), Direction.BOTH).isEmpty()
                        : catalog.get(f.camera()).isEmpty());
    }

    /**
     * Indica si un usuario sigue recibiendo avisos: aceptó el aviso de uso, está suscrito, no bloqueó el bot y
     * tiene permiso para usarlo.
     *
     * @param user identificador de Telegram del usuario
     * @return {@code true} si los recibe
     */
    private boolean receivesWarnings(long user) {
        var prefs = users.preferences(user);
        return prefs.accepted() && prefs.warnings() && !users.isBlocked(user) && bot.mayUse(user);
    }

    /** Resultado de volver a comprobar un aviso justo antes de enviarlo. */
    private enum Recheck {
        /** Sigue valiendo: se envía. */
        VALID,
        /** El usuario ya no recibe avisos (baja, bloqueo o sin permiso): no se envía ni se reintenta. */
        GONE,
        /**
         * Alguna incidencia ya no está, ha cambiado de nivel o no afecta a sus favoritos: se calcula de nuevo.
         */
        CHANGED
    }

    /**
     * Vuelve a comprobar un aviso justo antes de enviarlo, con los datos de ese momento.
     *
     * @param user identificador de Telegram del usuario
     * @param incidents incidencias del aviso, también las que solo se resumen
     * @return si se envía, se descarta o se vuelve a calcular
     */
    private Recheck recheck(long user, List<Incident> incidents) {
        if (!receivesWarnings(user) || warningsPaused(users)) {
            return Recheck.GONE;
        }
        var current = new HashMap<String, Incident>();
        for (Incident i : feeds.currentIncidents(clock.get(), MAX_INCIDENT_AGE)) {
            current.put(i.id(), i);
            feeds.sameAs(i).forEach(id -> current.putIfAbsent(id, i));
        }
        var favorites = users.favorites(user);
        var cameras = feeds.cameras();
        for (Incident i : incidents) {
            Incident now = current.get(i.id());
            if (now == null || now.warningLevel() != i.warningLevel()
                    || !BotController.affectsAny(favorites, now, cameras)) {
                return Recheck.CHANGED;
            }
        }
        return Recheck.VALID;
    }

    /**
     * Borra los intentos fallidos de avisos cuyas incidencias ya no se publican: no se volverán a intentar, y
     * sin esto sus contadores se acumularían mientras el bot siga en marcha.
     *
     * @param severe incidencias graves vigentes
     */
    private void forgetVanishedWarnings(List<Incident> severe) {
        var live = new HashSet<String>();
        for (Incident i : severe) {
            live.add(i.id());
            live.addAll(feeds.sameAs(i));
        }
        attempts.keySet().removeIf(key -> {
            // Claves «usuario|event:<id>:<nivel>»; las de las alertas programadas no se tocan.
            int start = key.indexOf("|event:");
            int end = key.lastIndexOf(':');
            return start >= 0 && end > start + 7 && !live.contains(key.substring(start + 7, end));
        });
    }

    /**
     * Incidencias graves agrupadas por carretera, para comprobar cada favorito solo con las de su carretera.
     * Las cámaras sin PK se comprueban por distancia con todas.
     */
    private static final class SevereIncidents {
        /** Incidencias graves de datos actuales, en el orden del parte. */
        final List<Incident> all;
        /** Posiciones en {@link #all} de las incidencias de cada carretera. */
        final Map<String, List<Integer>> byRoad = new HashMap<>();

        /**
         * Agrupa las incidencias por carretera.
         *
         * @param all incidencias graves de datos actuales
         */
        SevereIncidents(List<Incident> all) {
            this.all = all;
            for (int n = 0; n < all.size(); n++) {
                byRoad.computeIfAbsent(Roads.key(all.get(n).road()), k -> new ArrayList<>()).add(n);
            }
        }

        /**
         * Indica si no hay ninguna incidencia grave.
         *
         * @return {@code true} si no hay ninguna
         */
        boolean isEmpty() {
            return all.isEmpty();
        }

        /**
         * Las que pueden afectar a alguno de los favoritos, en el orden del parte.
         *
         * @param favorites favoritos del usuario
         * @param cameras catálogo, para saber qué cámaras no tienen PK
         * @return las incidencias candidatas
         */
        List<Incident> candidates(List<Favorite> favorites, CameraCatalog cameras) {
            var positions = new TreeSet<Integer>();
            for (Favorite f : favorites) {
                boolean withoutPk = !f.isSegment() && cameras.get(f.camera()).filter(c -> !c.hasPk()).isPresent();
                if (withoutPk) {
                    return all;
                }
                positions.addAll(byRoad.getOrDefault(Roads.key(f.road()), List.of()));
            }
            return positions.stream().map(all::get).toList();
        }
    }

    /**
     * Incidencias de las que aún hay que avisar a un usuario: nuevas o que han empeorado.
     *
     * @param user identificador de Telegram del usuario
     * @param candidates incidencias graves que afectan a sus favoritos
     * @param escalated recibe los identificadores de las que han empeorado desde el último aviso
     * @return las incidencias, en el orden del parte
     */
    private List<Incident> notWarnedYet(long user, List<Incident> candidates, Set<String> escalated) {
        var fresh = new ArrayList<Incident>();
        Set<String> sent = null;
        for (Incident i : candidates) {
            if (sent == null) {
                sent = users.sentKeys(user, "event:"); // Una consulta por usuario afectado, no una por incidencia.
            }
            int notified = highestNotified(sent, i);
            if (i.warningLevel() > notified && attempts.getOrDefault(user + "|" + warningKey(i), 0) < MAX_ATTEMPTS) {
                fresh.add(i);
                if (notified > 0) {
                    escalated.add(i.id()); // Ya se había avisado, pero ha empeorado.
                }
            }
        }
        return fresh;
    }

    /**
     * Calcula y encola el aviso de un usuario con las incidencias graves que afectan a sus favoritos.
     *
     * @param user identificador de Telegram del usuario
     * @param favorites sus favoritos
     * @param severe incidencias graves de datos actuales
     * @param cameras catálogo de cámaras
     */
    private void warnUser(long user, List<Favorite> favorites, SevereIncidents severe, CameraCatalog cameras) {
        var escalated = new HashSet<String>();
        var affecting = severe.candidates(favorites, cameras).stream()
                .filter(i -> BotController.affectsAny(favorites, i, cameras)).toList();
        var fresh = notWarnedYet(user, affecting, escalated);
        if (fresh.isEmpty()) {
            return;
        }
        if (warnedEnough(user)) {
            retryWarnings.add(user); // Se agruparán en un solo aviso en cuanto pase el periodo.
            return;
        }
        // Todas se registran como avisadas, también las que solo se resumen como «… y N más».
        var shown = List.copyOf(fresh.subList(0, Math.min(fresh.size(), MAX_WARNINGS_PER_MESSAGE)));
        int more = fresh.size() - shown.size();
        // También con los identificadores de la otra fuente, por si después solo queda aquella versión.
        var keys = fresh.stream().flatMap(i -> Stream.concat(Stream.of(i.id()), feeds.sameAs(i).stream())
                .map(id -> "event:" + id + ":" + i.warningLevel())).distinct().toList();
        boolean queued = deliver(user, keys, () -> {
            // Con el turno ya conseguido: mientras esperaba pudo darse de baja o resolverse alguna
            // incidencia.
            switch (recheck(user, fresh)) {
                case GONE -> throw new Cancelled();
                case CHANGED -> {
                    retryWarnings.add(user); // Se calcula de nuevo en la comprobación siguiente.
                    throw new Cancelled();
                }
                default -> bot.deliverWarning(user, shown, escalated, more);
            }
        }, outcome -> {
            switch (outcome) {
                case DELIVERED -> recentWarnings.merge(user, List.of(clock.get()),
                        (before, last) -> Stream.concat(before.stream(), last.stream()).toList());
                case RETRY -> retryWarnings.add(user);
                case GIVE_UP -> keys.forEach(k -> {
                    // Se desiste: se da por tratado para no reintentarlo indefinidamente.
                    users.markSent(user, k);
                    attempts.remove(user + "|" + k);
                });
                default -> {
                    // Cancelado: no se envió nada que anotar.
                }
            }
        });
        if (!queued) {
            // Alguna de estas incidencias ya se está avisando en otro envío (de un parte anterior).
            // No se descarta el resto: el usuario se vuelve a revisar en la comprobación siguiente, cuando
            // aquel envío haya terminado, y entonces el aviso y las claves registradas se calculan de nuevo
            // con las que sigan pendientes.
            retryWarnings.add(user);
        }
    }

    /**
     * Nivel más alto ya avisado de una incidencia, contando también sus versiones en la otra fuente.
     *
     * @param sent claves de envío del usuario con prefijo {@code event:}
     * @param i incidencia
     * @return el nivel, o 0 si no se avisó
     */
    private int highestNotified(Set<String> sent, Incident i) {
        int notified = notifiedLevel(sent, i.id(), i.road());
        for (String twin : feeds.sameAs(i)) {
            notified = Math.max(notified, notifiedLevel(sent, twin, i.road()));
        }
        return notified;
    }

    /**
     * Clave de envío del aviso de una incidencia en su nivel actual: {@code event:<id>:<nivel>}.
     *
     * @param i incidencia
     * @return la clave
     */
    static String warningKey(Incident i) {
        return "event:" + i.id() + ":" + i.warningLevel();
    }

    /**
     * Nivel más alto de la incidencia del que ya se avisó al usuario (0 si nunca).
     * Reconoce también las claves de versiones anteriores, para no repetir avisos al actualizar el bot:
     * {@code event:<situación>} (sin nivel, cuenta como el máximo), {@code event:<situación>:<nivel>} y
     * {@code event:<situación>:<carretera>:<nivel>}.
     *
     * @param sent claves {@code event:} ya enviadas al usuario
     * @param id identificador de la incidencia (o de su equivalente en otra fuente)
     * @param roadName carretera de la incidencia
     * @return el nivel, de 0 a 3
     */
    private static int notifiedLevel(Set<String> sent, String id, String roadName) {
        String situation = id.contains("/") ? id.substring(0, id.indexOf('/')) : id;
        if (sent.contains("event:" + id) || sent.contains("event:" + situation)) {
            return 3;
        }
        String road = Roads.key(roadName);
        for (int level = 3; level >= 1; level--) {
            if (sent.contains("event:" + id + ":" + level)
                    || sent.contains("event:" + situation + ":" + level)
                    || sent.contains("event:" + situation + ":" + road + ":" + level)) {
                return level;
            }
        }
        return 0;
    }

    /**
     * Encola una entrega en el carril del usuario y la registra como enviada solo si Telegram la acepta.
     *
     * <p>Primero espera uno de los {@link #MAX_PARALLEL_DELIVERIES} turnos de entrega y solo después entra en
     * el carril del usuario: mientras espera turno no ocupa el carril, y lo que el usuario pida entretanto no
     * queda detrás.
     *
     * <p>Se reservan <b>todas</b> sus claves mientras está en cola o enviándose: si alguna ya pertenece a
     * otra entrega en curso, esta no se encola (evita dos mensajes con la misma incidencia cuando dos partes
     * la seleccionan en distinto orden).
     *
     * @param user identificador de Telegram del usuario
     * @param keys    claves de envío que se registran al terminar (una por alerta o por incidencia avisada)
     * @param send    el envío
     * @param outcome recibe el resultado del intento
     * @return {@code false} si no se encoló porque alguna clave ya está en otra entrega en curso
     */
    private boolean deliver(long user, List<String> keys, SendLimiter.Sending send, Consumer<Outcome> outcome) {
        var ids = keys.stream().map(k -> user + "|" + k).toList();
        synchronized (inFlight) {
            if (ids.stream().anyMatch(inFlight::contains)) {
                return false; // Ya está en cola o enviándose.
            }
            inFlight.addAll(ids);
        }
        // Con las claves ya reservadas: quien la pidió pudo leer los envíos justo antes de que otra entrega
        // con las mismas claves terminara, y la habría repetido.
        boolean done;
        try {
            done = keys.stream().allMatch(k -> users.wasSent(user, k));
        } catch (RuntimeException e) {
            unreserve(ids); // Hasta encolarla, liberar las claves es cosa de quien la pidió.
            throw e;
        }
        if (done) {
            unreserve(ids);
            return true;
        }
        // El turno se devuelve una sola vez, lo devuelva la entrega o quien no pudo encolarla.
        var turn = new AtomicBoolean(true);
        Runnable releaseTurn = () -> {
            if (turn.getAndSet(false)) {
                deliveries.release();
            }
        };
        Runnable task = () -> {
            try {
                try {
                    // En segundo plano: cede el turno de envío a quien está usando el bot.
                    SendLimiter.background(send);
                } finally {
                    releaseTurn.run();
                }
                keys.forEach(k -> users.markSent(user, k));
                ids.forEach(attempts::remove);
                outcome.accept(Outcome.DELIVERED);
            } catch (Cancelled e) {
                ids.forEach(attempts::remove);
                outcome.accept(Outcome.CANCELLED);
            } catch (Postponed e) {
                outcome.accept(Outcome.POSTPONED);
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
        };
        // Como mucho unas cuantas entregas a la vez (no cientos de descargas de golpe).
        // Si hay turno libre se encola ya; si no, un hilo virtual lo espera (por orden de llegada) sin
        // detener la revisión de las alertas.
        // Al cerrar, las que esperan se abandonan: siguen pendientes en la base de datos para el próximo
        // arranque.
        if (freePermit()) {
            dispatch(user, task, ids, releaseTurn);
        } else {
            Thread.ofVirtual().name("delivery-wait").start(() -> {
                waiting.add(Thread.currentThread());
                try {
                    if (closed) {
                        unreserve(ids);
                        return;
                    }
                    deliveries.acquire();
                    if (closed) {
                        releaseTurn.run();
                        unreserve(ids);
                    } else {
                        dispatch(user, task, ids, releaseTurn);
                    }
                } catch (InterruptedException e) {
                    unreserve(ids);
                } finally {
                    waiting.remove(Thread.currentThread());
                }
            });
        }
        return true;
    }

    /**
     * Libera las claves reservadas de una entrega.
     *
     * @param ids claves («usuario|clave»)
     */
    private void unreserve(List<String> ids) {
        synchronized (inFlight) {
            ids.forEach(inFlight::remove);
        }
    }

    /**
     * Toma un turno de entrega si hay uno libre, respetando a los que ya esperan.
     *
     * @return {@code true} si se ha tomado un turno
     */
    private boolean freePermit() {
        try {
            return deliveries.tryAcquire(0, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Pasa al carril del usuario una entrega que ya tiene turno; si no se puede, libera el turno y sus
     * claves.
     *
     * @param user identificador de Telegram del usuario
     * @param task entrega
     * @param ids claves reservadas por la entrega («usuario|clave»)
     * @param releaseTurn devuelve el turno (una sola vez, aunque la entrega ya lo haya devuelto)
     */
    private void dispatch(long user, Runnable task, List<String> ids, Runnable releaseTurn) {
        try {
            dispatcher.accept(user, task);
        } catch (RuntimeException e) {
            releaseTurn.run();
            unreserve(ids);
            log.warn("No se pudo encolar una alerta o aviso: {}", e.toString());
        }
    }

    /**
     * Trata un envío fallido.
     * Si el usuario bloqueó el bot o borró su cuenta (Telegram responde 403), se suspenden sus alertas y
     * avisos sin borrarlos: se reanudan cuando vuelva a escribir al bot.
     * El resto de errores (red, límites de Telegram) se registran y se reintentan.
     *
     * @param user identificador de Telegram del usuario
     * @param e error del envío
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

    /**
     * Claves de entrega reservadas (en cola o enviándose), para las pruebas.
     *
     * @return el número de claves
     */
    int reserved() {
        return inFlight.size();
    }

    /**
     * Turnos de entrega libres, para las pruebas.
     *
     * @return el número de turnos
     */
    int freeDeliveries() {
        return deliveries.availablePermits();
    }

    @Override
    public void close() {
        closed = true;
        timer.shutdownNow();
        waiting.forEach(Thread::interrupt);
    }
}
