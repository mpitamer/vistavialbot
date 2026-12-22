/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import es.vistavial.adapters.telegram.Messenger.Target;
import es.vistavial.application.CameraCatalog;
import es.vistavial.application.Corridor;
import es.vistavial.application.MotionGuard;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.domain.RoadQuery;
import es.vistavial.domain.Roads;
import es.vistavial.ports.AccessPolicy;
import es.vistavial.ports.ActivityLog;
import es.vistavial.ports.ImageProvider;
import es.vistavial.ports.TrafficSource;
import es.vistavial.ports.UserRepository.Alarm;
import es.vistavial.ports.UserRepository.Favorite;
import es.vistavial.ports.UserRepository.Preferences;
import es.vistavial.ports.UserRepository.Setting;
import es.vistavial.ports.UserRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Entrada de la conversación del bot: recibe cada actualización de Telegram, la reparte en el carril de su
 * usuario, aplica los límites de uso y decide qué pantalla mostrar.
 *
 * <h2>Pantallas</h2>
 * Las pantallas están repartidas en grupos, uno por cada parte del menú, reunidos en {@link Screens}:
 * {@link MenuScreens} (menú, ayuda, modo acompañante), {@link CameraScreens} (cámaras, ficha y álbumes),
 * {@link NearbyScreens} («Cerca de mí», paneles y rutas), {@link IncidentScreens}, {@link AccidentScreens}
 * (accidentes y la cámara más próxima a cada uno), {@link FavoriteScreens} (favoritos y grupos),
 * {@link AlertScreens} (alertas programadas y entrega de alertas y avisos), {@link SettingsScreens} e
 * {@link InlineSearch} (modo inline).
 * Esta clase no compone pantallas: interpreta comandos, textos y botones y los dirige al grupo que
 * corresponde.
 * Solo atiende ella misma la confirmación del modo acompañante ({@code pax}), que repite la acción pendiente.
 *
 * <h2>Concurrencia</h2>
 * Las actualizaciones de un mismo usuario se procesan en orden en un hilo virtual dedicado («carril»),
 * mientras que las de usuarios distintos se atienden en paralelo.
 * El estado de cada conversación ({@link Session}) solo se toca desde el carril de su usuario.
 *
 * <h2>Navegación</h2>
 * Al pulsar un botón se edita el mensaje que lo contiene en lugar de enviar otro, para no llenar el chat.
 * Toda pantalla ofrece «‹ Atrás» y «🏠 Menú» (las pruebas lo comprueban tras cada acción).
 * Las preguntas que esperan un texto (un PK, una hora, un nombre) se guardan en {@link Session#prompt} y se
 * descartan al pulsar cualquier botón.
 *
 * <h2>Acciones de los botones</h2>
 * Cada botón lleva una acción corta con argumentos separados por «:», con el prefijo de versión de
 * {@link Keyboard}:
 * <table>
 *   <caption>Acciones</caption>
 *   <tr><th>Acción</th><th>Pantalla</th></tr>
 *   <tr><td>{@code menu}, {@code help}, {@code set}</td><td>menú principal, ayuda, ajustes</td></tr>
 * <tr><td>{@code types}, {@code grp:GRUPO:pág}, {@code road:VÍA[:pág]}</td><td>tipos de vía, carreteras,
 * tramos</td></tr>
 * <tr><td>{@code rng:VÍA:pk}, {@code rl:VÍA:pk:SENTIDO:pág}, {@code pk:VÍA:pk:SENTIDO:pág},
 * {@code rnp:VÍA[:pág]}</td><td>sentido de un tramo, cámaras de un tramo, cámaras de un PK, cámaras sin
 * PK</td></tr>
 * <tr><td>{@code cam|nx|pv|op|map|fav+|inc5:ID}</td><td>cámara: ver o actualizar, siguiente, anterior, otro
 * sentido, mapa, guardar, incidencias cercanas</td></tr>
 * <tr><td>{@code album[:desde[:VERSIÓN]]}, {@code segfav:VÍA:pk}</td><td>álbum de la última lista (por
 * bloques de 10), guardar un tramo</td></tr>
 * <tr><td>{@code loc[:VOLVER]}, {@code near}, {@code mun:CÓDIGO}, {@code panels}</td><td>pedir ubicación (y
 * adónde vuelve «Atrás»), cerca de ti, cerca de un municipio elegido de una lista, paneles</td></tr>
 * <tr><td>{@code inc}, {@code iprov:pág}, {@code iroads:pág}, {@code isearch}</td><td>menú de incidencias,
 * provincias, carreteras, búsqueda</td></tr>
 *   <tr><td>{@code ip:PROVINCIA:pág}, {@code ir:VÍA:pág}, {@code iw:pág}, {@code in:pág}, {@code if:pág}</td>
 *       <td>incidencias de una provincia, de una carretera, invernales, cercanas, en los favoritos</td></tr>
 * <tr><td>{@code acc}, {@code acl}, {@code acn|acf|ace:pág}, {@code acr:VÍA:pág}, {@code acp:PROVINCIA:pág},
 * {@code acm:CÓDIGO}</td><td>accidentes: elegir zona, pedir ubicación, listas cercana, en favoritos, de
 * España, de una carretera, de una provincia y de un municipio</td></tr>
 * <tr><td>{@code ac|acv|aco|acs:CLAVE}</td><td>accidente: foto de la cámara más próxima (o ficha si está
 * lejos), foto aunque esté lejos, álbum de la zona, guardar la cámara</td></tr>
 * <tr><td>{@code favs:pág}, {@code fo:ID[:pág]}, {@code fe:ID}, {@code fr:ID}, {@code fd:ID}, {@code fdy:ID},
 * {@code fall}, {@code fgd:GRUPO}</td><td>favoritos: lista, abrir, ficha, renombrar, confirmar y eliminar,
 * álbum de todos; deshacer un grupo sin borrar sus favoritos (botón anterior a 1.6.0)</td></tr>
 * <tr><td>{@code ng:VERSIÓN}, {@code ngl}, {@code ngt:CÁMARA[:VERSIÓN]}, {@code ngc}, {@code gch:pág},
 * {@code fgm:FAVORITO}, {@code gpk:GRUPO}, {@code gps:N}, {@code gpt}, {@code gp0}</td><td>guardar cámaras
 * cercanas en un grupo o mover un favorito: marcar, elegir grupo existente, sugerido, nuevo o
 * ninguno</td></tr>
 * <tr><td>{@code fg:GRUPO[:pág]}, {@code fga:GRUPO}, {@code fgr:GRUPO}, {@code fgx:GRUPO}, {@code fgxy:GRUPO}
 * </td><td>grupo: ver, álbum, renombrar, confirmar y eliminar con sus favoritos</td></tr>
 *   <tr><td>{@code cg:CÁMARA}</td><td>guardar en un grupo la cámara que se está viendo</td></tr>
 * <tr><td>{@code alerts}, {@code an}, {@code afp:pág}, {@code at:ID[:pág]}, {@code ad}, {@code ady:DÍAS},
 * {@code adt:DÍA}, {@code atime}, {@code atm:HH:MM}, {@code adel:ID}, {@code alalb:ID}</td><td>alertas:
 * lista, nueva (favoritos, días, hora), eliminar, álbum de una alerta</td></tr>
 *   <tr><td>{@code route}, {@code rres}</td><td>nueva ruta, volver al resultado de la última</td></tr>
 * <tr><td>{@code setr}, {@code setc}, {@code setd}, {@code rad:N}, {@code cnt:N}, {@code pdir:SENTIDO},
 * {@code warnon}, {@code warnoff}, {@code warn}, {@code lang:IDIOMA}, {@code plain}</td><td>ajustes:
 * pantallas y cambios ({@code warn}, de una versión anterior, solo muestra los ajustes)</td></tr>
 * <tr><td>{@code pax}, {@code accept}, {@code noop}</td><td>confirmar modo acompañante, aceptar el aviso de
 * uso, indicador de página</td></tr>
 * </table>
 * Telegram limita cada acción a 64 bytes; {@link Keyboard} lo comprueba al crear el botón.
 *
 * <p>El recorrido completo de una consulta, desde que llega de Telegram hasta que se envía la foto, está
 * descrito paso a paso en {@code docs/incorporacion.md}.
 */
public final class BotController implements AutoCloseable {

    /** Registro de la clase. */
    private static final Logger log = LoggerFactory.getLogger(BotController.class);

    /** Acciones por usuario y minuto; protege al bot y a los servidores públicos de un uso abusivo. */
    static final int MAX_ACTIONS_PER_MINUTE = 30;
    /** Actualizaciones de un usuario que puede haber en cola a la vez; las siguientes se descartan. */
    static final int MAX_QUEUED_PER_USER = 10;
    /** Tiempo tras el que un aviso de saturación pendiente ya no se envía: Telegram no lo aceptaría. */
    static final Duration NOTICE_TTL = Duration.ofSeconds(10);
    /** Espera en cola a partir de la cual se registra un aviso (indica carga alta). */
    private static final long SLOW_QUEUE_MILLIS = 5_000;
    /** Inactividad tras la que se libera la sesión de un usuario. */
    static final Duration SESSION_IDLE = Duration.ofHours(6);
    /** Margen alrededor del PK de una cámara favorita para considerar que una incidencia le afecta. */
    static final double FAVORITE_MARGIN_KM = 5;

    /** Envío de mensajes a Telegram. */
    private final Messenger out;
    /** Datos de tráfico. */
    private final TrafficSource feeds;
    /** Persistencia de usuarios. */
    private final UserRepository users;
    /** Chats con acceso a los comandos de administración. */
    private final Set<Long> admins;
    /** Reloj (inyectable para las pruebas). */
    private final Supplier<Instant> clock;
    /** Detector de movimiento (modo acompañante). */
    private final MotionGuard motion = new MotionGuard();
    /**
     * Carriles de procesamiento, uno por usuario: sus acciones se procesan en orden y las de usuarios
     * distintos, en paralelo, sin que nadie espere a otro.
     */
    private final UserLanes lanes = new UserLanes();
    /** Estado de la conversación de cada usuario activo. */
    private final ConcurrentMap<Long, Session> sessions = new ConcurrentHashMap<>();
    /** Pantallas del bot, agrupadas por parte del menú. */
    private final Screens screens;
    /** Registro de lo que consulta cada usuario; por defecto no se guarda nada. */
    private volatile ActivityLog activity = ActivityLog.NONE;
    /** Quién puede usar el bot; por defecto, todos. */
    private volatile AccessPolicy access = AccessPolicy.OPEN;
    /**
     * Comandos por nombre, en los dos idiomas.
     * Reciben {@code a[0]}, el comando en minúsculas y sin «@bot», y {@code a[1]} si el comando llevaba texto
     * detrás.
     */
    private final Map<String, ScreenGroup.Handler> commands = new HashMap<>();
    /** Respuestas del modo inline. */
    private final InlineSearch inline;
    /** Acciones de cada usuario en el minuto actual: {@code [minuto, acciones]}. */
    private final ConcurrentMap<Long, long[]> rate = new ConcurrentHashMap<>();
    /**
     * Actualizaciones de cada usuario en cola o en proceso, para limitarlas antes de encolar.
     * Se reservan y liberan de forma atómica; un usuario sin ninguna no tiene entrada.
     */
    private final ConcurrentMap<Long, Integer> queued = new ConcurrentHashMap<>();
    /**
     * Avisos de «demasiadas consultas», fuera del hilo que recibe las actualizaciones: si Telegram tarda en
     * responderlos, el resto de usuarios no espera.
     * Un solo hilo y una cola corta; lo que no cabe se descarta.
     */
    private final ThreadPoolExecutor throttleNotices = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(64), Thread.ofVirtual().name("throttle-notice").factory());
    /** Usuarios con un aviso de saturación pendiente: como mucho uno por usuario. */
    private final Set<Long> noticePending = ConcurrentHashMap.newKeySet();
    /** Avisos de saturación descartados (cola llena, ya había uno pendiente o caducados). */
    final AtomicLong droppedNotices = new AtomicLong();
    /** Limpieza periódica de la memoria de usuarios inactivos. */
    private final ScheduledExecutorService janitor =
            Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("housekeeping").factory());
    /** Límite de acciones por usuario y minuto (modificable en pruebas de carga). */
    int rateLimit = MAX_ACTIONS_PER_MINUTE;

    /**
     * Crea el controlador con sus pantallas, sus carriles de procesamiento y la limpieza periódica de
     * memoria.
     *
     * @param out    envío de mensajes a Telegram
     * @param feeds  datos de tráfico
     * @param users  persistencia de usuarios
     * @param images imágenes de las cámaras
     * @param admins chats con acceso a los comandos de administración
     * @param clock  reloj (inyectable para las pruebas)
     */
    public BotController(Messenger out, TrafficSource feeds, UserRepository users, ImageProvider images,
            Set<Long> admins, Supplier<Instant> clock) {
        this.out = out;
        this.feeds = feeds;
        this.users = users;
        this.admins = Set.copyOf(admins);
        this.clock = clock;
        this.screens = new Screens(out, feeds, users, images, clock, motion, sessions);
        this.inline = new InlineSearch(screens, user -> countAction(user) > rateLimit);
        onCommand((ctx, a) -> startCommand(ctx, a.length > 1), "/start");
        onCommand((ctx, a) -> screens.menu.menu(ctx), "/menu");
        onCommand((ctx, a) -> screens.cameras.roadGroups(ctx), "/camaras", "/cameras", "/carreteras", "/roads");
        onCommand((ctx, a) -> {
            ctx.s.locationBack = "menu";
            screens.nearby.askLocation(ctx, "near");
        }, "/cerca", "/near");
        onCommand((ctx, a) -> screens.incidents.incidentMenu(ctx), "/incidencias", "/incidents");
        onCommand((ctx, a) -> screens.accidents.zones(ctx), "/accidentes", "/accidents");
        onCommand((ctx, a) -> screens.incidents.incidents(ctx, "w", "", 0), "/puertos", "/winter");
        onCommand((ctx, a) -> screens.favorites.favorites(ctx, 0), "/favoritos", "/favourites", "/favorites");
        onCommand((ctx, a) -> screens.alerts.alerts(ctx), "/alertas", "/alerts");
        onCommand((ctx, a) -> screens.nearby.routeStart(ctx), "/ruta", "/route");
        onCommand((ctx, a) -> screens.settings.settings(ctx), "/ajustes", "/settings");
        onCommand((ctx, a) -> screens.menu.help(ctx), "/ayuda", "/help");
        onCommand((ctx, a) -> adminCommand(ctx, a[0]), "/stats", "/recargar", "/reload",
                "/pausar_avisos", "/pause_warnings", "/reanudar_avisos", "/resume_warnings");
        janitor.scheduleWithFixedDelay(this::housekeeping, 10, 10, TimeUnit.MINUTES);
    }

    /**
     * Registra un comando con todos sus nombres.
     *
     * @param handler lo que hace el comando
     * @param names sus nombres, con la barra
     */
    private void onCommand(ScreenGroup.Handler handler, String... names) {
        for (String name : names) {
            commands.put(name, handler);
        }
    }

    /**
     * Libera la memoria de los usuarios inactivos: sesiones sin actividad en {@link #SESSION_IDLE},
     * contadores de consultas de minutos pasados y ubicaciones en directo caducadas.
     * Así el consumo no crece con el número total de usuarios, sino solo con los que están usando el bot.
     */
    void housekeeping() {
        long now = clock.get().getEpochSecond();
        sessions.values().removeIf(s -> now - s.seen > SESSION_IDLE.toSeconds());
        rate.values().removeIf(w -> w[0] < now / 60);
        motion.purge(now);
    }

    /**
     * Registro de consultas: desde ese momento se anota quién pide qué y cuándo.
     *
     * @param activity el registro
     */
    public void setActivityLog(ActivityLog activity) {
        this.activity = activity;
    }

    /**
     * Nombre de usuario del bot, que aparece en la ayuda del modo inline ({@code @vistavialbot A-6 km 20}).
     *
     * @param username nombre de usuario sin la arroba
     */
    public void setBotUsername(String username) {
        if (username != null && !username.isBlank()) {
            screens.botUsername = username;
        }
    }

    // ================================================================ Registro en Telegram

    /**
     * Registra los comandos (en español e inglés), las descripciones del bot y el modo inline.
     *
     * @throws Exception si Telegram rechaza alguna de las llamadas o falla la red
     */
    public void register() throws Exception {
        var api = out.api();
        for (Texts t : List.of(Texts.ES, Texts.EN)) {
            var commands = new ArrayList<Map<String, String>>();
            for (String name : t.get("commands.list").split(",")) {
                commands.add(Map.of("command", name.strip(), "description", t.get("command." + name.strip())));
            }
            var fields = new LinkedHashMap<String, Object>();
            fields.put("commands", commands);
            if (t == Texts.EN) {
                fields.put("language_code", "en");
            }
            api.call("setMyCommands", fields);
            var description = new LinkedHashMap<String, Object>(Map.of("description", t.get("bot.description")));
            var shortDescription = new LinkedHashMap<String, Object>(
                    Map.of("short_description", t.get("bot.shortDescription")));
            if (t == Texts.EN) {
                description.put("language_code", "en");
                shortDescription.put("language_code", "en");
            }
            try {
                api.call("setMyDescription", description);
                api.call("setMyShortDescription", shortDescription);
            } catch (TelegramClient.TelegramException e) {
                log.debug("No se pudo actualizar la descripción del bot: {}", e.getMessage());
            }
        }
    }

    // ================================================================ Recepción

    /**
     * Encola una actualización en el carril de su usuario.
     *
     * @param update actualización recibida de {@code getUpdates}
     */
    public void enqueue(JsonNode update) {
        // La ubicación en directo se registra al recibirla, antes de encolar: si el usuario tiene un álbum en
        // preparación, el detector de movimiento ya conoce su velocidad cuando se va a enviar.
        for (String kind : List.of("message", "edited_message")) {
            JsonNode m = update.path(kind);
            if (m.has("location") && m.at("/chat/type").asText().equals("private")) {
                observeLiveLocation(m.at("/from/id").asLong(), m);
            }
        }
        long user = userOf(update);
        if (!reserve(user)) {
            // Admisión antes de encolar: quien pulsa sin parar no acumula trabajo sin límite en su carril; lo
            // que sobra se descarta.
            String callback = update.at("/callback_query/id").asText("");
            if (!callback.isEmpty()) {
                throttleNotice(user, callback);
            }
            return;
        }
        long enqueued = System.nanoTime();
        boolean accepted = lanes.submit(user, () -> {
            try {
                long waited = (System.nanoTime() - enqueued) / 1_000_000;
                if (waited > SLOW_QUEUE_MILLIS) {
                    log.warn("Una actualización esperó {} ms en su carril (carga alta o descarga lenta)", waited);
                }
                handle(update);
            } finally {
                release(user);
            }
        });
        if (!accepted) {
            release(user); // El bot se está deteniendo: la tarea no se ejecutará.
        }
    }

    /**
     * Reserva un hueco en la cola del usuario, si no ha llegado a {@link #MAX_QUEUED_PER_USER}.
     *
     * @param user identificador de Telegram del usuario
     * @return {@code true} si se ha reservado
     */
    private boolean reserve(long user) {
        var reserved = new boolean[1];
        queued.compute(user, (key, n) -> {
            int count = n == null ? 0 : n;
            if (count >= MAX_QUEUED_PER_USER) {
                return n;
            }
            reserved[0] = true;
            return count + 1;
        });
        return reserved[0];
    }

    /**
     * Libera un hueco de la cola del usuario; sin ninguno ocupado, se retira su entrada.
     *
     * @param user identificador de Telegram del usuario
     */
    private void release(long user) {
        queued.computeIfPresent(user, (key, n) -> n <= 1 ? null : n - 1);
    }

    /**
     * Avisa en segundo plano de que hay demasiadas consultas seguidas.
     * Como mucho un aviso pendiente por usuario, y se descarta si espera tanto que Telegram ya no lo
     * aceptaría.
     *
     * @param user identificador de Telegram del usuario
     * @param callback identificador de la pulsación que se responde
     */
    private void throttleNotice(long user, String callback) {
        if (!noticePending.add(user)) {
            droppedNotices.incrementAndGet();
            return;
        }
        long at = System.nanoTime();
        try {
            throttleNotices.execute(() -> {
                try {
                    if (System.nanoTime() - at > NOTICE_TTL.toNanos()) {
                        droppedNotices.incrementAndGet();
                    } else {
                        var text = Texts.of(users.preferences(user).language()).get("error.throttled");
                        out.toast(callback, text, false);
                    }
                } finally {
                    noticePending.remove(user);
                }
            });
        } catch (RejectedExecutionException e) {
            noticePending.remove(user);
            droppedNotices.incrementAndGet();
        }
    }

    /**
     * Ejecuta una tarea en el carril del usuario: en orden con sus demás acciones y en paralelo con otros
     * usuarios.
     *
     * @param user identificador de Telegram del usuario
     * @param task tarea
     * @throws RejectedExecutionException si el bot se está deteniendo y la tarea no se ejecutará
     */
    public void submit(long user, Runnable task) {
        if (!lanes.submit(user, task)) {
            throw new RejectedExecutionException("El bot se está deteniendo");
        }
    }

    /**
     * Usuario que originó una actualización (0 si no tiene), para asignarla a su carril.
     *
     * @param update actualización recibida
     * @return el identificador del usuario, o 0
     */
    private static long userOf(JsonNode update) {
        for (String kind : List.of("message", "edited_message", "callback_query", "inline_query")) {
            if (update.has(kind)) {
                return update.path(kind).at("/from/id").asLong();
            }
        }
        return 0;
    }

    /**
     * Anota la consulta en el registro de actividad, si aporta algo (véase {@link Requests#describe}).
     *
     * @param update actualización recibida
     */
    private void recordActivity(JsonNode update) {
        if (activity == ActivityLog.NONE) {
            return;
        }
        Requests.describe(update, feeds.cameras()).ifPresent(request -> {
            JsonNode from = update.has("callback_query") ? update.at("/callback_query/from")
                    : update.at("/message/from");
            long user = from.path("id").asLong();
            // De quien no tiene permiso solo se anota el intento: ni su texto ni su ubicación.
            String what = access.allows(user) ? request : "⛔ Sin permiso";
            activity.record(clock.get(), user, from.path("username").asText(""), what);
        });
    }

    /**
     * Fija quién puede usar el bot (listas negra y blanca).
     * Vale para todos, administradores incluidos, y se aplica en cada mensaje: quitar el permiso surte efecto
     * en la siguiente acción del usuario.
     *
     * @param access política de acceso
     */
    public void setAccessPolicy(AccessPolicy access) {
        this.access = access;
    }

    /**
     * Indica si un usuario puede usar el bot según las listas negra y blanca.
     *
     * @param user identificador de Telegram del usuario
     * @return {@code true} si puede
     */
    public boolean mayUse(long user) {
        return access.allows(user);
    }

    /**
     * Avisa a un usuario sin permiso de que no puede usar el bot.
     * Se le responde con un mensaje en el chat privado; si pulsó un botón, además se cierra su espera.
     * Las consultas inline y los mensajes editados no se responden, y no se avisa por encima del límite de
     * acciones por minuto.
     *
     * @param update actualización recibida
     * @param user identificador de Telegram del usuario
     * @throws Exception si Telegram no responde
     */
    private void refuse(JsonNode update, long user) throws Exception {
        boolean button = update.has("callback_query");
        if (countAction(user) > rateLimit || !button && !update.has("message")) {
            return;
        }
        Preferences prefs = users.preferences(user);
        String text = Texts.of(prefs.language()).get("access.denied");
        if (button) {
            out.toast(update.at("/callback_query/id").asText(), null, false);
        }
        long chat = chatOf(update);
        if (chat != 0) {
            out.text(Target.fresh(chat, prefs.plainText()), text, new Keyboard());
        }
    }

    /**
     * Procesa una actualización de forma síncrona (público para las pruebas).
     *
     * @param update actualización recibida
     */
    public void handle(JsonNode update) {
        try {
            recordActivity(update);
            long user = userOf(update);
            if (user != 0 && !access.allows(user)) {
                refuse(update, user);
            } else if (update.has("inline_query")) {
                inline.answer(update.path("inline_query"));
            } else if (update.has("callback_query")) {
                callback(update.path("callback_query"));
            } else if (update.has("message")) {
                message(update.path("message"), false);
            } else if (update.has("edited_message")) {
                message(update.path("edited_message"), true);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // El bot se está cerrando: no es un error que haya que comunicar.
        } catch (Exception e) {
            // Solo el tipo de error y dónde ocurrió: el mensaje de una excepción puede contener texto del
            // usuario (por ejemplo, «For input string: …»), y los registros no deben guardar nada de lo que
            // escriben.
            log.warn("Error al procesar la actualización {}: {}", update.path("update_id").asLong(), describe(e));
            long chat = chatOf(update);
            if (chat != 0) {
                try {
                    var t = Texts.of(users.preferences(chat).language());
                    out.text(Target.fresh(chat, false), t.get("error.generic"),
                            new Keyboard().row(t.get("btn.home"), "menu"));
                } catch (Exception ignored) {
                    // Tampoco se puede avisar (Telegram o la base de datos no responden): solo queda el
                    // registro.
                }
            }
        }
    }

    /**
     * Describe un error para el registro sin su mensaje: tipo de excepción y primera línea del código del bot
     * donde se produjo (por ejemplo, {@code NumberFormatException en BotController.action:640}), también de
     * su causa.
     *
     * @param e error
     * @return la descripción, sin datos del usuario
     */
    static String describe(Throwable e) {
        var out = new StringBuilder();
        for (Throwable t = e; t != null && out.length() < 300; t = t.getCause()) {
            if (!out.isEmpty()) {
                out.append(" ← causa: ");
            }
            out.append(t.getClass().getSimpleName());
            for (StackTraceElement frame : t.getStackTrace()) {
                if (frame.getClassName().startsWith("es.vistavial.")) {
                    String type = frame.getClassName().substring(frame.getClassName().lastIndexOf('.') + 1);
                    out.append(" en ").append(type).append('.').append(frame.getMethodName()).append(':')
                            .append(frame.getLineNumber());
                    break;
                }
            }
        }
        return out.toString();
    }

    /**
     * Chat privado de una actualización, al que avisar si falla; 0 si no es un chat privado.
     *
     * @param update actualización recibida
     * @return el identificador del chat, o 0
     */
    private static long chatOf(JsonNode update) {
        JsonNode m = update.has("callback_query") ? update.at("/callback_query/message")
                : update.has("message") ? update.path("message") : update.path("edited_message");
        return m.path("chat").path("type").asText().equals("private") ? m.at("/chat/id").asLong() : 0;
    }

    /**
     * Cuenta una acción del usuario en el minuto actual.
     * Devuelve el recuento en lugar de volver a leer el mapa: {@link #housekeeping()} puede retirar la
     * ventana entretanto desde otro hilo.
     *
     * @param user identificador de Telegram del usuario
     * @return las acciones del usuario en este minuto, incluida esta (por encima de {@link #rateLimit}, se
     * descarta)
     */
    private long countAction(long user) {
        long minute = clock.get().getEpochSecond() / 60;
        return rate.compute(user, (k, w) -> w == null || w[0] != minute ? new long[] {minute, 1}
                : new long[] {minute, w[1] + 1})[1];
    }

    /**
     * Si el mensaje es una ubicación en directo (o una actualización de ella), la registra en el detector de
     * movimiento.
     *
     * @param user identificador de Telegram del usuario
     * @param m mensaje recibido
     */
    private void observeLiveLocation(long user, JsonNode m) {
        JsonNode location = m.path("location");
        if (location.has("live_period")) {
            long sent = m.path("date").asLong();
            motion.update(user, m.path("message_id").asLong(),
                    new GeoPoint(location.path("latitude").asDouble(), location.path("longitude").asDouble()),
                    sent, m.path("edit_date").asLong(sent), location.path("live_period").asLong());
        }
    }

    /**
     * Procesa un mensaje de un chat privado: ubicación, comando, botón de un teclado de respuesta o texto
     * libre.
     *
     * @param m mensaje recibido
     * @param edited el mensaje es una edición; solo se usa para seguir la ubicación en directo
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void message(JsonNode m, boolean edited) throws Exception {
        if (!m.at("/chat/type").asText().equals("private")) {
            return;
        }
        long user = m.at("/from/id").asLong();
        observeLiveLocation(user, m);
        if (edited) {
            return; // Las ediciones solo actualizan la ubicación en directo.
        }
        Preferences prefs = users.preferences(user);
        users.setBlocked(user, false); // Si había bloqueado el bot, sus alertas y avisos se reanudan.
        var ctx = new Ctx(screens, user, Target.fresh(m.at("/chat/id").asLong(), prefs.plainText()), prefs, null);
        long actions = countAction(user);
        if (actions > rateLimit) {
            if (actions == rateLimit + 1) { // Se avisa una vez por minuto, no a cada mensaje descartado.
                out.text(ctx.target, ctx.t.get("error.throttled"), ScreenGroup.home(ctx));
            }
            return;
        }
        users.recordVisit(user);
        if (!prefs.accepted()) {
            screens.menu.welcome(ctx);
            return;
        }
        if (m.has("location")) {
            JsonNode l = m.path("location");
            screens.nearby.location(ctx, new GeoPoint(l.path("latitude").asDouble(), l.path("longitude").asDouble()));
            return;
        }
        text(ctx, m.path("text").asText("").strip());
    }

    /**
     * Atiende un mensaje de texto: los botones «Menú» y «Atrás» del teclado de respuesta, un comando o lo que
     * el usuario escribe (búsquedas y nombres).
     * Un mensaje sin texto (una foto, un sticker…) muestra el menú.
     *
     * @param ctx contexto de la acción
     * @param text texto sin espacios alrededor, o vacío
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void text(Ctx ctx, String text) throws Exception {
        if (isHomeButton(text)) {
            // Botón «Menú» del teclado de respuesta que acompaña a la petición de ubicación.
            ctx.s.prompt = "";
            screens.menu.menu(ctx);
        } else if (isReplyButton(text, "btn.back")) {
            // Botón «Atrás» del mismo teclado: abandona la petición y vuelve a la pantalla anterior.
            ctx.s.prompt = "";
            ctx.s.routeOrigin = null;
            action(ctx, ctx.s.locationBack);
        } else if (text.startsWith("/")) {
            ctx.s.prompt = "";
            command(ctx, text);
        } else if (!text.isEmpty()) {
            input(ctx, text);
        } else {
            screens.menu.menu(ctx);
        }
    }

    /**
     * Procesa la pulsación de un botón en línea.
     * Siempre responde a Telegram (aunque sea sin texto) para que el botón deje de mostrar el indicador de
     * carga.
     * Los botones de versiones anteriores del bot llevan al menú.
     *
     * @param cb pulsación recibida ({@code callback_query})
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void callback(JsonNode cb) throws Exception {
        long user = cb.at("/from/id").asLong();
        JsonNode m = cb.path("message");
        String callbackId = cb.path("id").asText();
        Preferences prefs = users.preferences(user);
        users.setBlocked(user, false);
        var target = new Target(m.at("/chat/id").asLong(user), m.path("message_id").asInt(),
                m.has("photo"), prefs.plainText());
        var ctx = new Ctx(screens, user, target, prefs, callbackId);
        try {
            if (countAction(user) > rateLimit) {
                ctx.toast = ctx.t.get("error.throttled");
                return;
            }
            String data = cb.path("data").asText("");
            if (!data.startsWith(Keyboard.VERSION + ":")) {
                ctx.toast = ctx.t.get("error.outdated");
                if (prefs.accepted()) {
                    screens.menu.menu(new Ctx(screens, user, target.asNew(), prefs, null));
                } else {
                    screens.menu.welcome(ctx);
                }
                return;
            }
            String action = data.substring(Keyboard.VERSION.length() + 1);
            if (action.equals("accept")) {
                users.update(user, Setting.ACCEPTED, true);
                screens.menu.menu(new Ctx(screens, user, target, users.preferences(user), null));
                return;
            }
            if (!prefs.accepted()) {
                screens.menu.welcome(ctx);
                return;
            }
            users.recordVisit(user);
            ctx.s.prompt = "";
            action(ctx, action);
        } finally {
            if (!ctx.acked) {
                out.toast(callbackId, ctx.toast, prefs.plainText());
            }
        }
    }

    // ================================================================ Comandos y texto libre

    /**
     * Ejecuta un comando ({@code /camaras}, {@code /cerca}…), en español o en inglés.
     * Los comandos desconocidos muestran la ayuda.
     *
     * @param ctx contexto de la acción
     * @param text texto del mensaje, empezando por «/»
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void command(Ctx ctx, String text) throws Exception {
        String[] parts = text.split("\\s+", 2);
        String command = parts[0].split("@", 2)[0].toLowerCase(Locale.ROOT);
        // Lo escrito tras el comando («/camaras A-6», «/incidencias AP-7», «/cerca Getafe»): se busca
        // directamente.
        String arg = parts.length > 1 ? parts[1].strip() : "";
        if (!arg.isEmpty() && commandWithArgument(ctx, command, arg)) {
            return;
        }
        String[] a = parts.length > 1 ? new String[] {command, parts[1]} : new String[] {command};
        // Un comando desconocido muestra la ayuda.
        commands.getOrDefault(command, (c, x) -> screens.menu.help(c)).handle(ctx, a);
    }

    /**
     * Ejecuta un comando con texto detrás: «/camaras A-6», «/incidencias AP-7», «/cerca Getafe»… busca
     * directamente.
     *
     * @param ctx contexto de la acción
     * @param command comando en minúsculas, sin «@bot»
     * @param arg lo escrito tras el comando, sin espacios alrededor
     * @return {@code false} si el comando no admite texto (se ejecuta como si no lo llevara)
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private boolean commandWithArgument(Ctx ctx, String command, String arg) throws Exception {
        switch (command) {
            case "/camaras", "/cameras", "/carreteras", "/roads" -> search(ctx, arg);
            case "/cerca", "/near" -> {
                if (!screens.nearby.municipality(ctx, arg)) {
                    screens.nearby.municipalityNotFound(ctx, arg);
                }
            }
            case "/incidencias", "/incidents" -> screens.incidents.incidentSearch(ctx, arg);
            case "/accidentes", "/accidents" -> screens.accidents.search(ctx, arg);
            default -> {
                return false;
            }
        }
        return true;
    }

    /**
     * {@code /start}: la bienvenida o, si llega con parámetro (desde el modo inline), el menú.
     *
     * @param ctx contexto de la acción
     * @param withPayload el comando lleva parámetro
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void startCommand(Ctx ctx, boolean withPayload) throws Exception {
        if (withPayload && ctx.needsConsent()) {
            screens.menu.askPassenger(ctx, "menu"); // Viene del modo inline con el usuario en movimiento.
        } else if (withPayload) {
            screens.menu.menu(ctx);
        } else {
            screens.menu.welcome(ctx);
        }
    }

    /**
     * Comandos de administración ({@code /stats}, {@code /recargar}, {@code /pausar_avisos} y
     * {@code /reanudar_avisos}); a los demás usuarios se les muestra la ayuda, como con cualquier comando
     * desconocido.
     *
     * @param ctx contexto de la acción
     * @param command comando en minúsculas
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void adminCommand(Ctx ctx, String command) throws Exception {
        if (!admins.contains(ctx.user)) {
            screens.menu.help(ctx);
            return;
        }
        switch (command) {
            case "/stats" -> screens.menu.stats(ctx);
            case "/pausar_avisos", "/pause_warnings" -> pauseWarnings(ctx, true);
            case "/reanudar_avisos", "/resume_warnings" -> pauseWarnings(ctx, false);
            default -> {
                feeds.refresh();
                out.text(ctx.target, ctx.t.get("admin.reloading"), ScreenGroup.home(ctx));
            }
        }
    }

    /**
     * Pausa o reanuda los avisos de incidencias de todos los usuarios (las alertas programadas siguen).
     * Sirve para cortar los avisos falsos si las fuentes de datos publicaran información manipulada.
     *
     * @param ctx contexto de la acción
     * @param paused {@code true} para pausarlos
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void pauseWarnings(Ctx ctx, boolean paused) throws Exception {
        users.saveState(AlertScheduler.WARNINGS_PAUSED, String.valueOf(paused));
        out.text(ctx.target, ctx.t.get(paused ? "admin.warningsPaused" : "admin.warningsResumed"),
                ScreenGroup.home(ctx));
    }

    /**
     * Interpreta un texto libre: primero como respuesta a la pregunta pendiente (nombre de un favorito, hora
     * de una alerta, coordenadas, PK…) y, si no hay ninguna, como búsqueda de carretera y PK.
     *
     * @param ctx contexto de la acción
     * @param text texto escrito por el usuario
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void input(Ctx ctx, String text) throws Exception {
        String prompt = ctx.s.prompt;
        String arg = ctx.s.promptArg;
        ctx.s.prompt = "";
        switch (prompt) {
            case "rename" -> {
                screens.favorites.renameFavorite(ctx, Long.parseLong(arg), text);
                return;
            }
            case "group-new", "group-rename" -> {
                groupName(ctx, prompt, Long.parseLong(arg), text);
                return;
            }
            case "alarm-time" -> {
                if (!screens.alerts.createAlarm(ctx, text)) {
                    ctx.s.prompt = "alarm-time";
                    out.text(ctx.target, ctx.t.get("alerts.timeInvalid"), screens.alerts.alarmTimeKeyboard(ctx));
                }
                return;
            }
            case "route-origin", "route-destination" -> {
                routePoint(ctx, prompt, text);
                return;
            }
            case "pk" -> {
                double pk = parseNumber(text);
                if (Double.isFinite(pk)) {
                    screens.cameras.searchPk(ctx, arg, pk, null);
                    return;
                }
                // No es un número: se busca como texto («A-6 km 20» en lugar de «20»).
            }
            case "incident-search" -> {
                screens.incidents.incidentSearch(ctx, text);
                return;
            }
            default -> {
                // Sin pregunta pendiente: se interpreta como búsqueda.
            }
        }
        search(ctx, text);
    }

    /**
     * Respuesta a «¿Nombre del grupo?»: crea el grupo o lo renombra; si el nombre queda vacío, lo vuelve a
     * pedir.
     *
     * @param ctx contexto de la acción
     * @param prompt {@code group-new} o {@code group-rename}
     * @param group grupo que se renombra (con {@code group-new}, el valor que se conserva al volver a
     * preguntar)
     * @param text texto escrito por el usuario
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void groupName(Ctx ctx, String prompt, long group, String text) throws Exception {
        String name = FavoriteScreens.cleanName(text, FavoriteScreens.MAX_GROUP_NAME);
        if (name.isEmpty()) {
            screens.favorites.askGroupName(ctx, prompt, group);
        } else if (prompt.equals("group-new")) {
            screens.favorites.applyGroup(ctx, users.addGroup(ctx.user, name));
        } else {
            screens.favorites.group(ctx, users.renameGroup(ctx.user, group, name), 0);
        }
    }

    /**
     * Respuesta a «¿Origen?» o «¿Destino?» de una ruta: dos coordenadas separadas por «/» o «;» calculan la
     * ruta directamente; una sola es el punto pedido.
     * Si no se entiende, se vuelve a preguntar.
     *
     * @param ctx contexto de la acción
     * @param prompt {@code route-origin} o {@code route-destination}
     * @param text texto escrito por el usuario
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void routePoint(Ctx ctx, String prompt, String text) throws Exception {
        if (text.contains("/") || text.contains(";")) {
            try {
                screens.nearby.route(ctx, Corridor.parse(text, NearbyScreens.ROUTE_WIDTH_KM));
                return;
            } catch (RuntimeException ignored) {
                // Se intenta como una sola coordenada.
            }
        }
        try {
            screens.nearby.location(ctx, parsePoint(text), prompt);
        } catch (RuntimeException e) {
            ctx.s.prompt = prompt;
            out.text(ctx.target, ctx.t.get("route.invalid"), ScreenGroup.home(ctx));
        }
    }

    /**
     * Busca cámaras por carretera y PK («A-6 km 20»), solo por carretera («A-6») o, si no es ninguna
     * carretera, por municipio («Getafe»: lo que hay cerca).
     *
     * @param ctx contexto de la acción
     * @param text texto escrito por el usuario
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void search(Ctx ctx, String text) throws Exception {
        Optional<RoadQuery> query = RoadQuery.parse(text);
        if (query.isPresent()) {
            screens.cameras.searchPk(ctx, query.get().road(), query.get().pk(), query.get().direction());
            return;
        }
        if (feeds.cameras().hasRoad(text)) {
            screens.cameras.roadRanges(ctx, Roads.key(text));
            return;
        }
        if (screens.nearby.municipality(ctx, text)) {
            return;
        }
        out.text(ctx.target, ctx.t.get("input.unknown", Views.html(Views.shorten(text, 40))),
                new Keyboard().row(ctx.t.get("btn.cameras"), "types", ctx.t.get("btn.help"), "help")
                        .row(ctx.t.get("btn.home"), "menu"));
    }

    /**
     * Número escrito por el usuario, con coma o punto y con «km» o «pk» delante; {@code NaN} si no lo es.
     *
     * @param text texto escrito por el usuario
     * @return el número, o {@code NaN}
     */
    private static double parseNumber(String text) {
        try {
            return Double.parseDouble(text.strip().replace(',', '.').replaceFirst("(?i)^(km|pk)\\s*", ""));
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    /**
     * Coordenada escrita como «lat,lon» o «lat lon».
     *
     * @param text texto escrito por el usuario
     * @return el punto
     * @throws IllegalArgumentException si el texto no es una coordenada válida
     */
    private static GeoPoint parsePoint(String text) {
        String[] parts = text.strip().split("\\s*,\\s*|\\s+");
        if (parts.length != 2) {
            throw new IllegalArgumentException("Coordenada no válida");
        }
        return new GeoPoint(Double.parseDouble(parts[0]), Double.parseDouble(parts[1]));
    }

    // ================================================================ Acciones de botones

    /**
     * Ejecuta la acción de un botón.
     * Las acciones son textos cortos con argumentos separados por «:» (véase la tabla de la clase); las
     * desconocidas muestran el menú.
     *
     * @param ctx contexto de la acción
     * @param action acción sin prefijo de versión
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void action(Ctx ctx, String action) throws Exception {
        String[] a = action.split(":", -1);
        if (a[0].equals("pax")) {
            confirmPassenger(ctx); // Aquí y no en una pantalla: repite la acción pendiente con este mismo método.
            return;
        }
        for (ScreenGroup group : screens.groups) {
            if (group.action(ctx, a)) {
                return;
            }
        }
        screens.menu.menu(ctx); // Prefijo desconocido (de una versión anterior o manipulado): al menú.
    }

    // ================================================================ Modo acompañante y teclados de
    // respuesta

    /**
     * Registra que el usuario viaja como acompañante y repite la acción que había pedido.
     *
     * @param ctx contexto de la acción
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void confirmPassenger(Ctx ctx) throws Exception {
        motion.confirmPassenger(ctx.user);
        ctx.toast = ctx.t.get("toast.passenger");
        ctx.ackNow(ctx.toast); // La acción que se repite puede ser un álbum lento.
        String pending = ctx.s.pending;
        ctx.s.pending = "";
        if (pending.isEmpty() || pending.equals("pax")) {
            screens.menu.menu(ctx);
        } else {
            action(ctx, pending);
        }
    }

    /**
     * Texto del botón «Menú» del teclado de respuesta, en cualquier idioma y con o sin emoji.
     *
     * @param text texto recibido
     * @return {@code true} si es el botón «Menú»
     */
    private static boolean isHomeButton(String text) {
        return isReplyButton(text, "btn.home");
    }

    /**
     * {@code true} si {@code text} es el texto del botón {@code key} en cualquier idioma, con o sin emoji.
     *
     * @param text texto recibido
     * @param key clave del texto del botón
     * @return {@code true} si coincide
     */
    private static boolean isReplyButton(String text, String key) {
        String typed = replyKey(text);
        return typed.equals(replyKey(Texts.ES.get(key))) || typed.equals(replyKey(Texts.EN.get(key)));
    }

    /**
     * Texto de un botón sin emojis, flechas «‹ ›» ni mayúsculas, para reconocerlo también si se escribe a
     * mano.
     *
     * @param text texto del botón
     * @return la forma normalizada
     */
    private static String replyKey(String text) {
        return Messenger.stripEmoji(text).replace("‹", "").replace("›", "").strip().toLowerCase(Locale.ROOT);
    }

    // ================================================================ Entregas programadas

    /**
     * Entrega una alerta programada en dos partes, resumen y álbum, para poder reintentar solo la que falle.
     * No se entrega a quien no puede usar el bot (listas negra y blanca).
     *
     * @param alarm alerta que se entrega
     * @param summarySent el resumen ya se envió en un intento anterior: solo se envía el álbum
     * @param onSummary   se ejecuta en cuanto Telegram acepta el resumen (para registrarlo)
     * @throws Exception si Telegram rechaza el envío o falla la red (la entrega se reintentará)
     */
    public void deliverAlarm(Alarm alarm, boolean summarySent, Runnable onSummary) throws Exception {
        if (!access.allows(alarm.user())) {
            return;
        }
        screens.alerts.deliverAlarm(alarm, summarySent, onSummary);
    }

    /**
     * Indica si una incidencia afecta a un favorito: dentro del tramo o, si es una cámara, a 5 km o menos de
     * su PK.
     * Las cámaras sin punto kilométrico (algunas autonómicas y urbanas) se guardan con PK 0, que no es su
     * posición: para ellas se mide la distancia desde la cámara, con el mismo margen.
     * Si una cámara guardada con PK 0 no está en el catálogo, no se considera afectada: no se sabe si ese PK
     * es real.
     *
     * @param f favorito
     * @param i incidencia
     * @param cameras catálogo actual, para saber si la cámara del favorito tiene PK
     * @return {@code true} si la incidencia le afecta
     */
    static boolean affects(Favorite f, Incident i, CameraCatalog cameras) {
        if (!f.isSegment()) {
            var known = cameras.get(f.camera());
            var camera = known.filter(c -> !c.hasPk());
            if (camera.isPresent()) {
                GeoPoint point = camera.get().point();
                return point != null && i.distanceKm(point) <= FAVORITE_MARGIN_KM;
            }
            if (known.isEmpty() && f.lo() == 0 && f.hi() == 0) {
                // Cámara sin PK (se guarda como PK 0) que aún no está en el catálogo (su fuente no ha cargado
                // o la cámara se ha retirado): no se sabe dónde está, y tomar el PK 0 daría avisos falsos.
                return false;
            }
        }
        return i.affects(f.road(), f.lo(), f.hi(), f.isSegment() ? 0 : FAVORITE_MARGIN_KM);
    }

    /**
     * Indica si una incidencia afecta a alguno de los favoritos, con el criterio de {@link #affects}.
     *
     * @param favorites favoritos del usuario
     * @param i incidencia
     * @param cameras catálogo actual
     * @return {@code true} si afecta al menos a uno
     */
    static boolean affectsAny(Collection<Favorite> favorites, Incident i, CameraCatalog cameras) {
        return favorites.stream().anyMatch(f -> affects(f, i, cameras));
    }

    /**
     * Envía un aviso de incidencias graves en los favoritos del usuario, si puede usar el bot.
     *
     * @param user identificador de Telegram del usuario
     * @param incidents incidencias que se muestran con su ficha
     * @param escalated identificadores de las que ya se habían avisado y han empeorado (se señalan)
     * @param more      incidencias nuevas que no caben en el mensaje y se resumen como «… y N más»
     * @throws Exception si Telegram rechaza el envío o falla la red (el aviso se reintentará)
     */
    public void deliverWarning(long user, List<Incident> incidents, Set<String> escalated, int more) throws Exception {
        if (!access.allows(user)) {
            return;
        }
        screens.alerts.deliverWarning(user, incidents, escalated, more);
    }

    @Override
    public void close() {
        janitor.shutdownNow();
        throttleNotices.shutdownNow();
        // Se terminan las acciones ya recibidas (por ejemplo, guardar un favorito) antes de cerrar la base de
        // datos, con un plazo para no bloquear el apagado.
        try {
            lanes.shutdown(Duration.ofSeconds(5));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        lanes.close();
    }
}
