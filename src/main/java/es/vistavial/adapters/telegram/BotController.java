/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import es.vistavial.adapters.telegram.Keyboard.Button;
import es.vistavial.adapters.telegram.Messenger.AlbumItem;
import es.vistavial.adapters.telegram.Messenger.Target;
import es.vistavial.application.CameraCatalog;
import es.vistavial.application.Corridor;
import es.vistavial.application.MotionGuard;
import es.vistavial.domain.Camera;
import es.vistavial.domain.Direction;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.domain.IncidentType;
import es.vistavial.domain.RoadQuery;
import es.vistavial.domain.Roads;
import es.vistavial.ports.ImageProvider.Snapshot;
import es.vistavial.ports.ImageProvider;
import es.vistavial.ports.TrafficSource;
import es.vistavial.ports.UserRepository.Alarm;
import es.vistavial.ports.UserRepository.Favorite;
import es.vistavial.ports.UserRepository.Preferences;
import es.vistavial.ports.UserRepository.Setting;
import es.vistavial.ports.UserRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Lógica de conversación del bot: interpreta cada actualización de Telegram y muestra la pantalla correspondiente.
 *
 * <h2>Concurrencia</h2>
 * Las actualizaciones de un mismo usuario se procesan en orden en un hilo virtual dedicado («carril»), mientras que
 * las de usuarios distintos se atienden en paralelo. El estado de cada conversación ({@link Session}) solo se toca
 * desde el carril de su usuario.
 *
 * <h2>Navegación</h2>
 * Al pulsar un botón se edita el mensaje que lo contiene en lugar de enviar otro, para no llenar el chat. Toda
 * pantalla ofrece «‹ Atrás» y «🏠 Menú» (las pruebas lo comprueban tras cada acción). Las preguntas que esperan un
 * texto (un PK, una hora, un nombre) se guardan en {@link Session#prompt} y se descartan al pulsar cualquier botón.
 *
 * <h2>Acciones de los botones</h2>
 * Cada botón lleva una acción corta con argumentos separados por «:», con el prefijo de versión de {@link Keyboard}:
 * <table>
 *   <caption>Acciones</caption>
 *   <tr><th>Acción</th><th>Pantalla</th></tr>
 *   <tr><td>{@code menu}, {@code help}, {@code set}</td><td>menú principal, ayuda, ajustes</td></tr>
 *   <tr><td>{@code types}, {@code grp:GRUPO:pág}, {@code road:VÍA[:pág]}</td><td>tipos de vía, carreteras,
 *       tramos</td></tr>
 *   <tr><td>{@code rng:VÍA:pk}, {@code rl:VÍA:pk:SENTIDO:pág}, {@code pk:VÍA:pk:SENTIDO:pág}</td><td>sentido de un
 *       tramo, cámaras de un tramo, cámaras de un PK</td></tr>
 *   <tr><td>{@code cam|nx|pv|op|map|fav+|inc5:ID}</td><td>cámara: ver o actualizar, siguiente, anterior, otro
 *       sentido, mapa, guardar, incidencias cercanas</td></tr>
 *   <tr><td>{@code album[:desde:VERSIÓN]}, {@code segfav:VÍA:pk}</td><td>álbum de la última lista (por bloques de 10),
 *       guardar un tramo</td></tr>
 *   <tr><td>{@code loc[:VOLVER]}, {@code near}, {@code panels}</td><td>pedir ubicación (y adónde vuelve «Atrás»),
 *       cerca de ti, paneles</td></tr>
 *   <tr><td>{@code inc}, {@code iprov:pág}, {@code iroads:pág}, {@code isearch}</td><td>menú de incidencias,
 *       provincias, carreteras, búsqueda</td></tr>
 *   <tr><td>{@code ip:PROVINCIA:pág}, {@code ir:VÍA:pág}, {@code iw:pág}, {@code in:pág}, {@code if:pág}</td>
 *       <td>incidencias de una provincia, de una carretera, invernales, cercanas, en los favoritos</td></tr>
 *   <tr><td>{@code favs:pág}, {@code fo:ID[:pág]}, {@code fe:ID}, {@code fr:ID}, {@code fd:ID}, {@code fdy:ID},
 *       {@code fall}</td><td>favoritos: lista, abrir, ficha, renombrar, confirmar y eliminar, álbum de todos</td></tr>
 *   <tr><td>{@code ng:VERSIÓN}, {@code ngl}, {@code ngt:CÁMARA:VERSIÓN}, {@code ngc}, {@code gch:pág},
 *       {@code fgm:FAVORITO}, {@code gpk:GRUPO},
 *       {@code gps:N}, {@code gpt}, {@code gp0}</td><td>guardar cámaras cercanas en un grupo o mover un favorito:
 *       marcar, elegir grupo existente, sugerido, nuevo o ninguno</td></tr>
 *   <tr><td>{@code fg:GRUPO[:pág]}, {@code fga:GRUPO}, {@code fgr:GRUPO}, {@code fgd:GRUPO}</td><td>grupo: ver, álbum,
 *       renombrar, deshacer</td></tr>
 *   <tr><td>{@code alerts}, {@code an}, {@code afp:pág}, {@code at:ID:pág}, {@code ad}, {@code ady:DÍAS}, {@code adt:DÍA},
 *       {@code atime}, {@code atm:HH:MM}, {@code adel:ID}, {@code alalb:ID}</td><td>alertas: lista, nueva (favoritos,
 *       días, hora), eliminar, álbum de una alerta</td></tr>
 *   <tr><td>{@code route}, {@code rres}</td><td>nueva ruta, volver al resultado de la última</td></tr>
 *   <tr><td>{@code setr}, {@code setc}, {@code setd}, {@code rad:N}, {@code cnt:N}, {@code pdir:SENTIDO},
 *       {@code warnon}, {@code warnoff}, {@code lang:IDIOMA}, {@code plain}</td><td>ajustes: pantallas y cambios</td></tr>
 *   <tr><td>{@code pax}, {@code accept}, {@code noop}</td><td>confirmar modo acompañante, aceptar el aviso de uso,
 *       indicador de página</td></tr>
 * </table>
 * Telegram limita cada acción a 64 bytes; {@link Keyboard} lo comprueba al crear el botón.
 */
public final class BotController implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(BotController.class);

    /** Acciones por usuario y minuto; protege al bot y a los servidores públicos de un uso abusivo. */
    static final int MAX_ACTIONS_PER_MINUTE = 30;
    /** Actualizaciones de un usuario que puede haber en cola a la vez; las siguientes se descartan. */
    static final int MAX_QUEUED_PER_USER = 10;
    /** Espera en cola a partir de la cual se registra un aviso (indica carga alta). */
    private static final long SLOW_QUEUE_MILLIS = 5_000;
    /** Radio de las incidencias que se muestran con una cámara. */
    static final double CAMERA_INCIDENT_RADIUS_KM = 5;
    /** Anchura, a cada lado, de la franja de una ruta. */
    static final double ROUTE_WIDTH_KM = 5;
    /** Margen alrededor del PK de una cámara favorita para considerar que una incidencia le afecta. */
    static final double FAVORITE_MARGIN_KM = 5;
    /** Longitud, en km, de los tramos en que se divide una carretera. */
    private static final int RANGE_SIZE = 50;
    /** Hora escrita por el usuario: {@code 7:40}, {@code 07.40}, {@code 7h40}. */
    private static final Pattern CLOCK = Pattern.compile("^\\s*(\\d{1,2})[:.h]?(\\d{2})\\s*$");
    /** Opciones del radio de búsqueda, en km. */
    private static final List<Integer> RADII = List.of(5, 10, 25, 50, 100);
    /** Opciones del número de cámaras cercanas. */
    private static final List<Integer> COUNTS = List.of(1, 3, 5, 10);
    /** Inactividad tras la que se libera la sesión de un usuario. */
    static final Duration SESSION_IDLE = Duration.ofHours(6);
    /** Longitud máxima del nombre de un grupo de favoritos. */
    static final int MAX_GROUP_NAME = 30;
    /** Grupos por página al elegir el grupo de destino. */
    private static final int GROUPS_PER_PAGE = 8;

    private final Messenger out;
    private final TrafficSource feeds;
    private final UserRepository users;
    private final ImageProvider images;
    private final Set<Long> admins;
    private final Supplier<Instant> clock;
    /** Nombre de usuario del bot en Telegram. */
    private volatile String botUsername = "vistavialbot";
    /** Detector de movimiento (modo acompañante). */
    private final MotionGuard motion = new MotionGuard();
    /**
     * Carriles de procesamiento: cada usuario se asigna siempre al mismo, así sus acciones se procesan en orden y las
     * de usuarios distintos, en paralelo.
     */
    private final ExecutorService[] lanes = new ExecutorService[32];
    /** Estado de la conversación de cada usuario activo. */
    private final ConcurrentMap<Long, Session> sessions = new ConcurrentHashMap<>();
    /** Acciones de cada usuario en el minuto actual: {@code [minuto, acciones]}. */
    private final ConcurrentMap<Long, long[]> rate = new ConcurrentHashMap<>();
    /** Actualizaciones de cada usuario en cola o en proceso, para limitarlas antes de encolar. */
    private final ConcurrentMap<Long, AtomicInteger> queued = new ConcurrentHashMap<>();
    /** Limpieza periódica de la memoria de usuarios inactivos. */
    private final ScheduledExecutorService janitor =
            Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("housekeeping").factory());
    /** Límite de acciones por usuario y minuto (modificable en pruebas de carga). */
    int rateLimit = MAX_ACTIONS_PER_MINUTE;

    /** Estado efímero de la conversación (no se persiste). */
    static final class Session {
        /**
         * Pregunta pendiente que espera un texto: {@code pk}, {@code rename}, {@code alarm-time},
         * {@code incident-search}, {@code route-origin} o {@code route-destination}; vacía si no hay ninguna.
         */
        String prompt = "";
        /** Argumento de la pregunta pendiente (la carretera del PK, el favorito a renombrar). */
        String promptArg = "";
        /** Última ubicación consultada en «Cerca de mí». */
        GeoPoint location;
        /** Origen de la ruta en preparación. */
        GeoPoint routeOrigin;
        /** Cámaras de la última lista mostrada, para el botón de álbum. */
        List<Camera> album = List.of();
        /** Favoritos elegidos para la alerta en preparación. */
        List<Long> alarmFavorites = List.of();
        /** Días elegidos para la alerta en preparación (1 = lunes … 7 = domingo). */
        String alarmDays = "";
        /** Acción que se repite cuando el usuario confirma que viaja como acompañante. */
        String pending = "";
        /**
         * Versión de {@link #album}: los botones de álbum la llevan, y uno de un mensaje anterior a la lista actual se
         * reconoce como caducado en lugar de enviar las cámaras de otra lista.
         */
        int albumSeq;
        /** Destino del botón «Atrás» tras un álbum o una lista de incidencias cercanas. */
        String albumBack = "menu";
        /** Destino de «Atrás» en las listas de incidencias y paneles cercanos. */
        String nearBack = "near";
        /** Destino de «Atrás» mientras se pide una ubicación (teclado de respuesta). */
        String locationBack = "menu";
        /** Última ruta calculada, para volver a ella tras un álbum. */
        Corridor lastRoute;
        /** Cámaras de la última búsqueda «Cerca de mí», entre las que se eligen las que se guardan en un grupo. */
        List<Camera> nearCameras = List.of();
        /**
         * Versión de {@link #nearCameras}: los botones la llevan y, si se hizo otra búsqueda después, un botón de un
         * mensaje anterior se reconoce como caducado en lugar de actuar sobre la lista nueva.
         */
        int nearSeq;
        /** Identificadores de las cámaras marcadas para guardarlas en un grupo. */
        List<String> groupCameras = List.of();
        /** Favorito que se va a mover de grupo (0 si se están guardando cámaras cercanas). */
        long groupFavorite;
        /** Última actividad (segundos Unix), para liberar las sesiones inactivas. */
        volatile long seen;
    }

    /** Contexto de la actualización en curso. */
    private final class Ctx {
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
         * @param user       usuario de Telegram
         * @param target     chat y, si la acción viene de un botón, mensaje que lo contiene
         * @param prefs      preferencias del usuario
         * @param callbackId consulta del botón pulsado (para responder con una notificación breve), o {@code null}
         */
        Ctx(long user, Target target, Preferences prefs, String callbackId) {
            this.user = user;
            this.target = target;
            this.prefs = prefs;
            this.t = Texts.of(prefs.language());
            this.v = new Views(t, clock.get(), prefs.plainText());
            this.s = sessions.computeIfAbsent(user, k -> new Session());
            this.s.seen = clock.get().getEpochSecond();
            this.callbackId = callbackId;
        }

        /** El usuario se desplaza y no ha confirmado que viaja como acompañante. */
        boolean needsConsent() {
            return motion.needsConsent(user, clock.get().getEpochSecond());
        }

        /**
         * Confirma la pulsación a Telegram en este momento, con {@code text} como notificación breve (puede estar
         * vacío). Las acciones que descargan varias imágenes lo hacen al empezar: si esperasen a terminar, el botón se
         * quedaría «cargando» y Telegram descartaría la respuesta pasados unos segundos.
         */
        void ackNow(String text) {
            if (!acked && callbackId != null) {
                out.toast(callbackId, text, prefs.plainText());
                acked = true;
            }
        }

        /** El usuario confirmó que viaja como acompañante en su ubicación en directo actual. */
        boolean passenger() {
            return motion.isPassenger(user, clock.get().getEpochSecond());
        }

        /**
         * Marca de la opción elegida. En lectura simplificada los emojis se eliminan, así que se usa «✓», que no es un
         * emoji y los lectores de pantalla leen como «marca de verificación».
         */
        String mark(boolean on) {
            return on ? (prefs.plainText() ? "✓ " : "✅ ") : "";
        }
    }

    /**
     * Crea el controlador con sus 32 carriles de procesamiento y la limpieza periódica de memoria.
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
        this.images = images;
        this.admins = Set.copyOf(admins);
        this.clock = clock;
        for (int i = 0; i < lanes.length; i++) {
            lanes[i] = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("lane-" + i).factory());
        }
        janitor.scheduleWithFixedDelay(this::housekeeping, 10, 10, TimeUnit.MINUTES);
    }

    /**
     * Libera la memoria de los usuarios inactivos: sesiones sin actividad en {@link #SESSION_IDLE}, contadores de
     * consultas de minutos pasados y ubicaciones en directo caducadas. Así el consumo no crece con el número total de
     * usuarios, sino solo con los que están usando el bot.
     */
    void housekeeping() {
        long now = clock.get().getEpochSecond();
        sessions.values().removeIf(s -> now - s.seen > SESSION_IDLE.toSeconds());
        rate.values().removeIf(w -> w[0] < now / 60);
        queued.values().removeIf(q -> q.get() == 0);
        motion.purge(now);
    }

    /** Nombre de usuario del bot, que aparece en la ayuda del modo inline ({@code @vistavialbot A-6 km 20}). */
    public void setBotUsername(String username) {
        if (username != null && !username.isBlank()) {
            this.botUsername = username;
        }
    }

    // ================================================================ Registro en Telegram

    /** Registra los comandos (en español e inglés), las descripciones del bot y el modo inline. */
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

    /** Encola una actualización en el carril de su usuario. */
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
        var queue = queued.computeIfAbsent(user, k -> new AtomicInteger());
        if (queue.incrementAndGet() > MAX_QUEUED_PER_USER) {
            // Admisión antes de encolar: alguien que pulsa sin parar no retrasa a los demás usuarios de su carril.
            queue.decrementAndGet();
            String callback = update.at("/callback_query/id").asText("");
            if (!callback.isEmpty()) {
                out.toast(callback, Texts.of(users.preferences(user).language()).get("error.throttled"), false);
            }
            return;
        }
        long enqueued = System.nanoTime();
        submit(user, () -> {
            try {
                long waited = (System.nanoTime() - enqueued) / 1_000_000;
                if (waited > SLOW_QUEUE_MILLIS) {
                    log.warn("Una actualización esperó {} ms en su carril (carga alta o descarga lenta)", waited);
                }
                handle(update);
            } finally {
                queue.decrementAndGet();
            }
        });
    }

    /** Ejecuta una tarea en el carril del usuario: en orden con sus demás acciones y en paralelo con otros usuarios. */
    public void submit(long user, Runnable task) {
        lanes[Math.floorMod(Long.hashCode(user), lanes.length)].execute(task);
    }

    /** Usuario que originó una actualización (0 si no tiene), para asignarla a su carril. */
    private static long userOf(JsonNode update) {
        for (String kind : List.of("message", "edited_message", "callback_query", "inline_query")) {
            if (update.has(kind)) {
                return update.path(kind).at("/from/id").asLong();
            }
        }
        return 0;
    }

    /** Procesa una actualización de forma síncrona (público para las pruebas). */
    public void handle(JsonNode update) {
        try {
            if (update.has("inline_query")) {
                inline(update.path("inline_query"));
            } else if (update.has("callback_query")) {
                callback(update.path("callback_query"));
            } else if (update.has("message")) {
                message(update.path("message"), false);
            } else if (update.has("edited_message")) {
                message(update.path("edited_message"), true);
            }
        } catch (Exception e) {
            // Solo el tipo de error y dónde ocurrió: el mensaje de una excepción puede contener texto del usuario
            // (por ejemplo, «For input string: …»), y los registros no deben guardar nada de lo que escriben.
            log.warn("Error al procesar la actualización {}: {}", update.path("update_id").asLong(), describe(e));
            long chat = chatOf(update);
            if (chat != 0) {
                try {
                    var t = Texts.of(users.preferences(chat).language());
                    out.text(Target.fresh(chat, false), t.get("error.generic"), new Keyboard().row(t.get("btn.home"), "menu"));
                } catch (Exception ignored) {
                    // Sin conexión con Telegram: no hay a quién avisar.
                }
            }
        }
    }

    /**
     * Describe un error para el registro sin su mensaje: tipo de excepción y primera línea del código del bot donde se
     * produjo (por ejemplo, {@code NumberFormatException en BotController.action:640}), también de su causa.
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
            if (t.getCause() == t) {
                break;
            }
        }
        return out.toString();
    }

    /** Chat privado de una actualización, al que avisar si falla; 0 si no es un chat privado. */
    private static long chatOf(JsonNode update) {
        JsonNode m = update.has("callback_query") ? update.at("/callback_query/message")
                : update.has("message") ? update.path("message") : update.path("edited_message");
        return m.path("chat").path("type").asText().equals("private") ? m.at("/chat/id").asLong() : 0;
    }

    /** Cuenta una acción del usuario y devuelve {@code true} si supera {@link #rateLimit} en el minuto actual. */
    private boolean throttled(long user) {
        long minute = clock.get().getEpochSecond() / 60;
        long[] window = rate.compute(user, (k, w) -> w == null || w[0] != minute ? new long[] {minute, 1}
                : new long[] {minute, w[1] + 1});
        return window[1] > rateLimit;
    }

    /**
     * Si el mensaje es una ubicación en directo (o una actualización de ella), la registra en el detector de
     * movimiento.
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
     * Procesa un mensaje de un chat privado: ubicación, comando, botón de un teclado de respuesta o texto libre.
     *
     * @param edited el mensaje es una edición; solo se usa para seguir la ubicación en directo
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
        var ctx = new Ctx(user, Target.fresh(m.at("/chat/id").asLong(), prefs.plainText()), prefs, null);
        if (throttled(user)) {
            if (rate.get(user)[1] == rateLimit + 1) {
                out.text(ctx.target, ctx.t.get("error.throttled"), home(ctx));
            }
            return;
        }
        users.recordVisit(user);
        if (!prefs.accepted()) {
            welcome(ctx);
            return;
        }
        if (m.has("location")) {
            JsonNode l = m.path("location");
            location(ctx, new GeoPoint(l.path("latitude").asDouble(), l.path("longitude").asDouble()));
            return;
        }
        String text = m.path("text").asText("").strip();
        if (isHomeButton(text)) {
            // Botón «Menú» del teclado de respuesta que acompaña a la petición de ubicación.
            ctx.s.prompt = "";
            menu(ctx);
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
            menu(ctx);
        }
    }

    /**
     * Procesa la pulsación de un botón en línea. Siempre responde a Telegram (aunque sea sin texto) para que el botón
     * deje de mostrar el indicador de carga. Los botones de versiones anteriores del bot llevan al menú.
     */
    private void callback(JsonNode cb) throws Exception {
        long user = cb.at("/from/id").asLong();
        JsonNode m = cb.path("message");
        String callbackId = cb.path("id").asText();
        Preferences prefs = users.preferences(user);
        users.setBlocked(user, false);
        var target = new Target(m.at("/chat/id").asLong(user), m.path("message_id").asInt(),
                m.has("photo"), prefs.plainText());
        var ctx = new Ctx(user, target, prefs, callbackId);
        try {
            if (throttled(user)) {
                ctx.toast = ctx.t.get("error.throttled");
                return;
            }
            String data = cb.path("data").asText("");
            if (!data.startsWith(Keyboard.VERSION + ":")) {
                ctx.toast = ctx.t.get("error.outdated");
                if (prefs.accepted()) {
                    menu(new Ctx(user, target.asNew(), prefs, null));
                } else {
                    welcome(ctx);
                }
                return;
            }
            String action = data.substring(Keyboard.VERSION.length() + 1);
            if (action.equals("accept")) {
                users.update(user, Setting.ACCEPTED, true);
                menu(new Ctx(user, target, users.preferences(user), null));
                return;
            }
            if (!prefs.accepted()) {
                welcome(ctx);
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
     * Ejecuta un comando ({@code /camaras}, {@code /cerca}…), en español o en inglés. Los comandos desconocidos
     * muestran la ayuda.
     */
    private void command(Ctx ctx, String text) throws Exception {
        String command = text.split("\\s+", 2)[0].split("@", 2)[0].toLowerCase();
        switch (command) {
            case "/start" -> {
                if (text.contains(" ") && ctx.needsConsent()) {
                    askPassenger(ctx, "menu"); // Viene del modo inline con el usuario en movimiento.
                } else if (text.contains(" ")) {
                    menu(ctx);
                } else {
                    welcome(ctx);
                }
            }
            case "/menu" -> menu(ctx);
            case "/camaras", "/cameras" -> roadGroups(ctx);
            case "/cerca", "/near" -> {
                ctx.s.locationBack = "menu";
                askLocation(ctx, "near");
            }
            case "/incidencias", "/incidents" -> incidentMenu(ctx);
            case "/puertos", "/winter" -> incidents(ctx, "w", "", 0);
            case "/favoritos", "/favourites", "/favorites" -> favorites(ctx, 0);
            case "/alertas", "/alerts" -> alerts(ctx);
            case "/ruta", "/route" -> routeStart(ctx);
            case "/ajustes", "/settings" -> settings(ctx);
            case "/ayuda", "/help" -> help(ctx);
            case "/stats" -> {
                if (admins.contains(ctx.user)) {
                    stats(ctx);
                } else {
                    help(ctx);
                }
            }
            case "/recargar", "/reload" -> {
                if (admins.contains(ctx.user)) {
                    feeds.refresh();
                    out.text(ctx.target, ctx.t.get("admin.reloading"), home(ctx));
                } else {
                    help(ctx);
                }
            }
            default -> help(ctx);
        }
    }

    /**
     * Interpreta un texto libre: primero como respuesta a la pregunta pendiente (nombre de un favorito, hora de una
     * alerta, coordenadas, PK…) y, si no hay ninguna, como búsqueda de carretera y PK.
     */
    private void input(Ctx ctx, String text) throws Exception {
        String prompt = ctx.s.prompt;
        String arg = ctx.s.promptArg;
        ctx.s.prompt = "";
        switch (prompt) {
            case "rename" -> {
                renameFavorite(ctx, Long.parseLong(arg), text);
                return;
            }
            case "group-new", "group-rename" -> {
                String name = cleanName(text, MAX_GROUP_NAME);
                if (name.isEmpty()) {
                    askGroupName(ctx, prompt, Long.parseLong(arg));
                } else if (prompt.equals("group-new")) {
                    applyGroup(ctx, users.addGroup(ctx.user, name));
                } else {
                    long id = users.renameGroup(ctx.user, Long.parseLong(arg), name);
                    group(ctx, id, 0);
                }
                return;
            }
            case "alarm-time" -> {
                if (!createAlarm(ctx, text)) {
                    ctx.s.prompt = "alarm-time";
                    out.text(ctx.target, ctx.t.get("alerts.timeInvalid"), alarmTimeKeyboard(ctx));
                }
                return;
            }
            case "route-origin", "route-destination" -> {
                if (text.contains("/") || text.contains(";")) {
                    try {
                        route(ctx, Corridor.parse(text, ROUTE_WIDTH_KM));
                        return;
                    } catch (RuntimeException ignored) {
                        // Se intenta como una sola coordenada.
                    }
                }
                try {
                    location(ctx, parsePoint(text), prompt);
                } catch (RuntimeException e) {
                    ctx.s.prompt = prompt;
                    out.text(ctx.target, ctx.t.get("route.invalid"), home(ctx));
                }
                return;
            }
            case "pk" -> {
                double pk = parseNumber(text);
                if (Double.isFinite(pk)) {
                    searchPk(ctx, arg, pk, null);
                    return;
                }
            }
            case "incident-search" -> {
                incidentSearch(ctx, text);
                return;
            }
            default -> {
                // Sin pregunta pendiente: se interpreta como búsqueda.
            }
        }
        Optional<RoadQuery> query = RoadQuery.parse(text);
        if (query.isPresent()) {
            searchPk(ctx, query.get().road(), query.get().pk(), query.get().direction());
            return;
        }
        if (feeds.cameras().hasRoad(text)) {
            roadRanges(ctx, Roads.key(text));
            return;
        }
        out.text(ctx.target, ctx.t.get("input.unknown", Views.html(Views.shorten(text, 40))),
                new Keyboard().row(ctx.t.get("btn.cameras"), "types", ctx.t.get("btn.help"), "help")
                        .row(ctx.t.get("btn.home"), "menu"));
    }

    /** Número escrito por el usuario, con coma o punto y con «km» o «pk» delante; {@code NaN} si no lo es. */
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
     * Ejecuta la acción de un botón. Las acciones son textos cortos con argumentos separados por «:» (véase la tabla de
     * la clase); las desconocidas muestran el menú.
     */
    private void action(Ctx ctx, String action) throws Exception {
        String[] a = action.split(":", -1);
        switch (a[0]) {
            case "menu" -> menu(ctx);
            case "help" -> help(ctx);
            case "noop" -> ctx.toast = ctx.t.get("toast.page"); // Indicador de página.
            case "pax" -> confirmPassenger(ctx);
            case "alalb" -> {
                ctx.ackNow("");
                var alarm = users.alarms(ctx.user).stream().filter(x -> x.id() == Long.parseLong(a[1])).findFirst();
                if (alarm.isPresent()) {
                    ctx.s.albumBack = "alerts";
                    album(ctx, expand(ctx.user, alarm.get().favorites()), "alalb:" + a[1]);
                } else {
                    alerts(ctx);
                }
            }
            // Cámaras
            case "types" -> roadGroups(ctx);
            case "grp" -> roads(ctx, Roads.Group.valueOf(a[1]), Integer.parseInt(a[2]));
            case "road" -> roadRanges(ctx, a[1], a.length > 2 ? Integer.parseInt(a[2]) : 0);
            case "rng" -> rangeDirections(ctx, a[1], Integer.parseInt(a[2]));
            case "rl" -> rangeList(ctx, a[1], Integer.parseInt(a[2]), Direction.valueOf(a[3]), Integer.parseInt(a[4]));
            case "pk" -> pkList(ctx, a[1], Double.parseDouble(a[2]), Direction.valueOf(a[3]), Integer.parseInt(a[4]));
            case "segfav" -> saveSegment(ctx, a[1], Integer.parseInt(a[2]));
            case "cam", "nx", "pv", "op", "map", "fav+", "inc5" -> cameraAction(ctx, a[0], a[1]);
            case "album" -> {
                if (a.length > 2 && !a[2].equals(String.valueOf(ctx.s.albumSeq))) {
                    // Botón de un álbum anterior: su lista ya no está disponible.
                    ctx.toast = ctx.t.get("toast.staleList");
                    return;
                }
                ctx.ackNow("");
                album(ctx, ctx.s.album, "album", a.length > 1 ? Integer.parseInt(a[1]) : 0);
            }
            // Cerca de mí
            case "loc" -> {
                ctx.s.locationBack = a.length > 1 ? action.substring("loc:".length()) : "menu";
                askLocation(ctx, "near");
            }
            case "near" -> {
                if (ctx.s.location == null) {
                    askLocation(ctx, "near");
                } else {
                    nearby(ctx, ctx.s.location);
                }
            }
            case "panels" -> panels(ctx);
            // Incidencias
            case "inc" -> incidentMenu(ctx);
            case "iprov" -> provinces(ctx, Integer.parseInt(a[1]));
            case "iroads" -> incidentRoads(ctx, Integer.parseInt(a[1]));
            case "ip" -> incidents(ctx, "p", a[1], Integer.parseInt(a[2]));
            case "ir" -> incidents(ctx, "r", a[1], Integer.parseInt(a[2]));
            case "iw" -> incidents(ctx, "w", "", Integer.parseInt(a[1]));
            case "in" -> incidents(ctx, "n", "", Integer.parseInt(a[1]));
            case "if" -> incidents(ctx, "f", "", Integer.parseInt(a[1]));
            case "isearch" -> {
                ctx.s.prompt = "incident-search";
                out.text(ctx.target, ctx.t.get("incidents.searchPrompt"), back(ctx, "inc"));
            }
            // Favoritos
            case "favs" -> favorites(ctx, Integer.parseInt(a[1]));
            case "fo" -> openFavorite(ctx, Long.parseLong(a[1]), a.length > 2 ? Integer.parseInt(a[2]) : 0);
            case "fr" -> askRename(ctx, Long.parseLong(a[1]));
            case "fe" -> editFavorite(ctx, Long.parseLong(a[1]));
            // Grupos de favoritos
            case "ng" -> {
                if (staleNearList(ctx, a)) {
                    return;
                }
                ctx.s.groupCameras = List.of();
                ctx.s.groupFavorite = 0;
                groupPickCameras(ctx);
            }
            case "ngl" -> groupPickCameras(ctx);
            case "ngt" -> {
                if (!staleNearList(ctx, a.length > 2 ? new String[] {a[0], a[2]} : a)) {
                    toggleGroupCamera(ctx, a[1]);
                }
            }
            case "ngc" -> groupChoose(ctx, 0);
            case "gch" -> groupChoose(ctx, Integer.parseInt(a[1]));
            case "fgm" -> {
                ctx.s.groupFavorite = Long.parseLong(a[1]);
                ctx.s.groupCameras = List.of();
                groupChoose(ctx, 0);
            }
            case "gpk" -> {
                // Botón de un mensaje anterior: el grupo puede haberse deshecho desde entonces.
                long id = Long.parseLong(a[1]);
                if (users.group(ctx.user, id).isPresent()) {
                    applyGroup(ctx, id);
                } else {
                    groupChoose(ctx, 0);
                }
            }
            case "gps" -> applyGroup(ctx, users.addGroup(ctx.user, ctx.t.get("group.name." + a[1])));
            case "gp0" -> applyGroup(ctx, 0);
            case "gpt" -> askGroupName(ctx, "group-new", 0);
            case "fg" -> group(ctx, Long.parseLong(a[1]), a.length > 2 ? Integer.parseInt(a[2]) : 0);
            case "fga" -> {
                ctx.ackNow("");
                long id = Long.parseLong(a[1]);
                ctx.s.albumBack = "fg:" + id;
                album(ctx, expand(ctx.user, groupFavorites(ctx.user, id)), "fga:" + id);
            }
            case "fgr" -> askGroupName(ctx, "group-rename", Long.parseLong(a[1]));
            case "fgd" -> {
                users.removeGroup(ctx.user, Long.parseLong(a[1]));
                ctx.toast = ctx.t.get("toast.ungrouped");
                favorites(ctx, 0);
            }
            case "fd" -> confirmRemove(ctx, Long.parseLong(a[1]));
            case "fdy" -> {
                users.removeFavorite(ctx.user, Long.parseLong(a[1]));
                ctx.toast = ctx.t.get("toast.removed");
                favorites(ctx, 0);
            }
            case "fall" -> {
                ctx.ackNow("");
                ctx.s.albumBack = "favs:0";
                album(ctx, expand(ctx.user, users.favorites(ctx.user).stream().map(Favorite::id).toList()), "fall");
            }
            // Alertas
            case "alerts" -> alerts(ctx);
            case "an" -> {
                ctx.s.alarmFavorites = List.of();
                ctx.s.alarmDays = "";
                alarmFavorites(ctx);
            }
            case "at" -> toggleAlarmFavorite(ctx, Long.parseLong(a[1]), a.length > 2 ? Integer.parseInt(a[2]) : 0);
            case "afp" -> alarmFavorites(ctx, Integer.parseInt(a[1]));
            case "ad" -> alarmDays(ctx);
            case "ady" -> {
                ctx.s.alarmDays = a[1];
                alarmTime(ctx);
            }
            case "adt" -> toggleAlarmDay(ctx, a[1]);
            case "atime" -> alarmTime(ctx);
            case "atm" -> {
                if (!createAlarm(ctx, a[1] + ":" + a[2])) {
                    alarmTime(ctx);
                }
            }
            case "adel" -> {
                users.removeAlarm(ctx.user, Long.parseLong(a[1]));
                ctx.toast = ctx.t.get("toast.alarmRemoved");
                alerts(ctx);
            }
            // Ruta
            case "route" -> routeStart(ctx);
            case "rres" -> {
                if (ctx.s.lastRoute == null) {
                    routeStart(ctx);
                } else {
                    route(ctx, ctx.s.lastRoute);
                }
            }
            // Ajustes
            case "set" -> settings(ctx);
            case "setr" -> settingOptions(ctx, "r");
            case "setc" -> settingOptions(ctx, "c");
            case "setd" -> settingOptions(ctx, "d");
            case "rad" -> updateSetting(ctx, Setting.RADIUS, Integer.parseInt(a[1]));
            case "cnt" -> updateSetting(ctx, Setting.COUNT, Integer.parseInt(a[1]));
            case "pdir" -> updateSetting(ctx, Setting.DIRECTION, Direction.valueOf(a[1]));
            case "warnon" -> setWarnings(ctx, true);
            case "warnoff" -> setWarnings(ctx, false);
            // Botón de una versión anterior (alternaba el estado): se muestra el ajuste sin cambiarlo.
            case "warn" -> settings(ctx);
            case "lang" -> {
                users.update(ctx.user, Setting.LANGUAGE, a[1].equals("en") ? "en" : "es");
                settings(new Ctx(ctx.user, ctx.target, users.preferences(ctx.user), null));
            }
            case "plain" -> {
                users.update(ctx.user, Setting.PLAIN_TEXT, !ctx.prefs.plainText());
                var updated = users.preferences(ctx.user);
                settings(new Ctx(ctx.user, new Target(ctx.target.chatId(), ctx.target.messageId(),
                        ctx.target.photo(), updated.plainText()), updated, null));
            }
            default -> menu(ctx);
        }
    }

    // ================================================================ Pantallas generales

    /** Teclado con un único botón «🏠 Menú». */
    private Keyboard home(Ctx ctx) {
        return new Keyboard().row(ctx.t.get("btn.home"), "menu");
    }

    /** Fila estándar «‹ Atrás» (a {@code action}) y «🏠 Menú». */
    private Keyboard back(Ctx ctx, String action) {
        return new Keyboard().row(ctx.t.get("btn.back"), action, ctx.t.get("btn.home"), "menu");
    }

    /** Bienvenida con el aviso de uso responsable, que hay que aceptar antes de usar el bot. */
    private void welcome(Ctx ctx) throws Exception {
        out.text(ctx.target, ctx.t.get("welcome"), new Keyboard().row(ctx.t.get("btn.accept"), "accept"));
    }

    /** Menú principal con el estado de los datos. */
    private void menu(Ctx ctx) throws Exception {
        var t = ctx.t;
        var text = new StringBuilder(t.get("menu.title"));
        CameraCatalog catalog = feeds.cameras();
        if (catalog.size() > 0) {
            text.append("\n").append(t.get("menu.status", t.integer(catalog.size()),
                    t.integer(feeds.incidents().size()), ctx.v.age(feeds.updated(TrafficSource.INCIDENTS))));
        } else {
            text.append("\n").append(t.get("menu.loading"));
        }
        text.append("\n\n").append(t.get("menu.hint"));
        var keyboard = new Keyboard()
                .row(t.get("btn.cameras"), "types", t.get("btn.near"), "loc")
                .row(t.get("btn.incidents"), "inc", t.get("btn.winter"), "iw:0")
                .row(t.get("btn.favorites"), "favs:0", t.get("btn.alerts"), "alerts")
                .row(t.get("btn.route"), "route", t.get("btn.settings"), "set")
                .row(t.get("btn.help"), "help");
        out.text(ctx.target, text.toString(), keyboard);
    }

    /** Pantalla de ayuda. */
    private void help(Ctx ctx) throws Exception {
        out.text(ctx.target, ctx.t.get("help", botUsername), home(ctx));
    }

    /** Estadísticas de uso y estado de cada fuente (solo administradores). */
    private void stats(Ctx ctx) throws Exception {
        long[] totals = users.totals();
        var lines = new ArrayList<String>();
        lines.add(ctx.t.get("admin.stats", totals[0], totals[1], totals[2], totals[3], images.cached()));
        for (var status : feeds.status().values()) {
            lines.add((status.healthy() ? "✅ " : "⚠️ ") + "<b>" + status.name() + "</b> · " + status.records()
                    + " · " + ctx.v.age(status.updated())
                    + (status.lastError().isEmpty() ? "" : "\n   <i>" + Views.html(status.lastError()) + "</i>"));
        }
        out.text(ctx.target, String.join("\n", lines), home(ctx));
    }

    /**
     * El usuario se desplaza: antes de enviar imágenes se le pide que confirme que viaja como acompañante. Si lo
     * confirma, se ejecuta {@code pendingAction} (la acción que había pedido).
     */
    private void askPassenger(Ctx ctx, String pendingAction) throws Exception {
        ctx.s.pending = pendingAction;
        out.text(ctx.target.photo() ? ctx.target.asNew() : ctx.target, ctx.t.get("passenger.ask"), new Keyboard()
                .row(ctx.t.get("btn.passenger"), "pax")
                .row(ctx.t.get("btn.back"), ctx.s.albumBack, ctx.t.get("btn.home"), "menu"));
    }

    /** Registra que el usuario viaja como acompañante y repite la acción que había pedido. */
    private void confirmPassenger(Ctx ctx) throws Exception {
        motion.confirmPassenger(ctx.user);
        ctx.toast = ctx.t.get("toast.passenger");
        ctx.ackNow(ctx.toast); // La acción que se repite puede ser un álbum lento.
        String pending = ctx.s.pending;
        ctx.s.pending = "";
        if (pending.isEmpty() || pending.equals("pax")) {
            menu(ctx);
        } else {
            action(ctx, pending);
        }
    }

    /** Texto del botón «Menú» del teclado de respuesta, en cualquier idioma y con o sin emoji. */
    private static boolean isHomeButton(String text) {
        return isReplyButton(text, "btn.home");
    }

    /** {@code true} si {@code text} es el texto del botón {@code key} en cualquier idioma, con o sin emoji. */
    private static boolean isReplyButton(String text, String key) {
        String typed = replyKey(text);
        return typed.equals(replyKey(Texts.ES.get(key))) || typed.equals(replyKey(Texts.EN.get(key)));
    }

    /** Texto de un botón sin emojis, flechas «‹ ›» ni mayúsculas, para reconocerlo también si se escribe a mano. */
    private static String replyKey(String text) {
        return Messenger.stripEmoji(text).replaceAll("[‹›]", "").strip().toLowerCase(Locale.ROOT);
    }

    /** Comprueba que ya se descargó el catálogo de cámaras; si no, avisa al usuario y devuelve {@code false}. */
    private boolean catalogReady(Ctx ctx) throws Exception {
        if (feeds.cameras().size() > 0) {
            return true;
        }
        out.text(ctx.target, ctx.t.get("catalog.loading"), home(ctx));
        return false;
    }

    // ================================================================ Paginación

    /** Elementos de la página {@code page} (desde 0) con {@code size} elementos por página. */
    private static <T> List<T> page(List<T> list, int page, int size) {
        int from = Math.max(0, page) * size;
        return from >= list.size() ? List.of() : list.subList(from, Math.min(list.size(), from + size));
    }

    /**
     * Añade la fila de paginación si hay más de una página.
     *
     * @param prefix acción de las páginas, a la que se añade el número de página
     */
    private void pager(Ctx ctx, Keyboard keyboard, String prefix, int page, int total, int size) {
        int pages = (total + size - 1) / size;
        if (pages <= 1) {
            return;
        }
        // Solo los botones que llevan a algún sitio, y un indicador corto («2 de 5») que cabe en un tercio de fila.
        var row = new ArrayList<Button>();
        if (page > 0) {
            row.add(Button.of(ctx.t.get("btn.prevPage"), prefix + (page - 1)));
        }
        row.add(Button.of(ctx.t.get("page", page + 1, pages), "noop"));
        if (page + 1 < pages) {
            row.add(Button.of(ctx.t.get("btn.nextPage"), prefix + (page + 1)));
        }
        keyboard.add(row);
    }

    // ================================================================ Cámaras por carretera

    /** Primer paso de «Cámaras»: tipos de vía. */
    private void roadGroups(Ctx ctx) throws Exception {
        if (!catalogReady(ctx)) {
            return;
        }
        var t = ctx.t;
        var keyboard = new Keyboard();
        for (Roads.Group group : Roads.Group.values()) {
            long count = feeds.cameras().roadNames().stream().filter(r -> Roads.group(r) == group).count();
            keyboard.row(t.get("group." + group.name()) + " (" + count + ")", "grp:" + group.name() + ":0");
        }
        out.text(ctx.target, t.get("cameras.groups", t.integer(feeds.cameras().size())), keyboard.add(
                back(ctx, "menu").rows().getFirst()));
    }

    /** Carreteras de un tipo de vía, con el número de cámaras de cada una. */
    private void roads(Ctx ctx, Roads.Group group, int page) throws Exception {
        var catalog = feeds.cameras();
        var names = catalog.roadNames().stream().filter(r -> Roads.group(r) == group).toList();
        var buttons = page(names, page, 15).stream()
                .map(r -> Button.of(r + " (" + catalog.road(r).size() + ")", "road:" + Roads.key(r)))
                .toList();
        var keyboard = new Keyboard().grid(buttons, 3);
        pager(ctx, keyboard, "grp:" + group.name() + ":", page, names.size(), 15);
        keyboard.add(back(ctx, "types").rows().getFirst());
        out.text(ctx.target, ctx.t.get("cameras.roads", ctx.t.get("group." + group.name()), names.size()), keyboard);
    }

    /** Tramos de 50 km de una carretera; véase {@link #roadRanges(Ctx, String, int)}. */
    private void roadRanges(Ctx ctx, String roadKey) throws Exception {
        roadRanges(ctx, roadKey, 0);
    }

    /**
     * Tramos de 50 km de una carretera con su número de cámaras; deja pendiente la pregunta «escribe un PK». Las
     * carreteras sin PK (cámaras urbanas) muestran la lista de cámaras paginada.
     */
    private void roadRanges(Ctx ctx, String roadKey, int page) throws Exception {
        var t = ctx.t;
        var cameras = feeds.cameras().road(roadKey);
        if (cameras.isEmpty()) {
            out.text(ctx.target, t.get("road.unknown", Views.html(roadKey)), back(ctx, "types"));
            return;
        }
        String name = cameras.getFirst().road();
        if (cameras.stream().noneMatch(Camera::hasPk)) {
            // Cámaras urbanas sin punto kilométrico: lista directa, paginada.
            chooseCamera(ctx, cameras, "road:" + roadKey + ":", page, "grp:" + Roads.group(name).name() + ":0",
                    t.get("cameras.list", Views.html(name), cameras.size()));
            return;
        }
        ctx.s.prompt = "pk";
        ctx.s.promptArg = roadKey;
        var counts = new TreeMap<Integer, Integer>();
        cameras.stream().filter(Camera::hasPk)
                .forEach(c -> counts.merge((int) Math.floor(c.pk() / RANGE_SIZE) * RANGE_SIZE, 1, Integer::sum));
        var buttons = counts.entrySet().stream()
                .map(e -> Button.of(t.get("range.button", e.getKey(), e.getKey() + RANGE_SIZE, e.getValue()),
                        "rng:" + roadKey + ":" + e.getKey()))
                .toList();
        var keyboard = new Keyboard().grid(buttons, 2);
        keyboard.add(back(ctx, "grp:" + Roads.group(name).name() + ":0").rows().getFirst());
        out.text(ctx.target, t.get("road.ranges", Views.html(name), cameras.size()), keyboard);
    }

    /** Elección del sentido dentro de un tramo, o la lista directa si la fuente no publica sentidos. */
    private void rangeDirections(Ctx ctx, String roadKey, int lo) throws Exception {
        var t = ctx.t;
        var catalog = feeds.cameras();
        var all = catalog.range(roadKey, lo, lo + RANGE_SIZE, Direction.BOTH);
        if (all.isEmpty()) {
            roadRanges(ctx, roadKey);
            return;
        }
        if (all.stream().noneMatch(c -> c.direction() == Direction.UP || c.direction() == Direction.DOWN)) {
            // La fuente no publica el sentido (p. ej. cámaras de Cataluña): preguntar por él no aportaría nada.
            rangeList(ctx, roadKey, lo, Direction.BOTH, 0);
            return;
        }
        String name = all.getFirst().road();
        var keyboard = new Keyboard();
        for (Direction d : List.of(Direction.UP, Direction.DOWN)) {
            int n = catalog.range(roadKey, lo, lo + RANGE_SIZE, d).size();
            if (n > 0) {
                keyboard.row(ctx.v.direction(d) + " (" + n + ")", "rl:" + roadKey + ":" + lo + ":" + d.name() + ":0");
            }
        }
        keyboard.row(ctx.v.direction(Direction.BOTH) + " (" + all.size() + ")",
                "rl:" + roadKey + ":" + lo + ":BOTH:0");
        keyboard.row(t.get("btn.saveSegment"), "segfav:" + roadKey + ":" + lo);
        keyboard.add(back(ctx, "road:" + roadKey).rows().getFirst());
        out.text(ctx.target, t.get("range.directions", Views.html(name), lo, lo + RANGE_SIZE), keyboard);
    }

    /** Cámaras de un tramo en el sentido elegido. */
    private void rangeList(Ctx ctx, String roadKey, int lo, Direction d, int page) throws Exception {
        var list = feeds.cameras().range(roadKey, lo, lo + RANGE_SIZE, d);
        if (list.isEmpty()) {
            rangeDirections(ctx, roadKey, lo);
            return;
        }
        String title = ctx.t.get("range.list", Views.html(list.getFirst().road()), lo, lo + RANGE_SIZE,
                ctx.v.direction(d), list.size());
        // Si no hubo pregunta de sentido (fuente sin sentidos), «Atrás» vuelve a los tramos para no entrar en bucle.
        boolean directions = list.stream().anyMatch(c -> c.direction() == Direction.UP || c.direction() == Direction.DOWN);
        String back = directions ? "rng:" + roadKey + ":" + lo : "road:" + roadKey;
        chooseCamera(ctx, list, "rl:" + roadKey + ":" + lo + ":" + d.name() + ":", page, back,
                title);
    }

    /**
     * Busca la cámara más próxima a un PK. Si no hay en el sentido preferido, busca en ambos; si hay cámara en ambos
     * sentidos del mismo punto, deja elegir.
     *
     * @param requested sentido indicado por el usuario, o {@code null} para usar su sentido preferido
     */
    private void searchPk(Ctx ctx, String roadKey, double pk, Direction requested) throws Exception {
        if (!catalogReady(ctx)) {
            return;
        }
        var t = ctx.t;
        var catalog = feeds.cameras();
        if (!catalog.hasRoad(roadKey)) {
            out.text(ctx.target, t.get("road.unknown", Views.html(roadKey)), back(ctx, "types"));
            return;
        }
        Direction direction = requested != null ? requested : ctx.prefs.direction();
        var found = catalog.closestByPk(roadKey, pk, direction);
        if (found.isEmpty() && direction != Direction.BOTH) {
            direction = Direction.BOTH;
            found = catalog.closestByPk(roadKey, pk, direction);
        }
        if (found.isEmpty()) {
            roadRanges(ctx, roadKey);
            return;
        }
        double distance = Math.abs(found.getFirst().pk() - pk);
        if (distance > 0.5) {
            ctx.toast = t.get("toast.closestPk", t.pk(found.getFirst().pk()));
        }
        if (found.size() == 1 && requested == null && direction == Direction.BOTH) {
            // Si hay cámara del otro sentido en el mismo punto, se ofrece elegir.
            Camera only = found.getFirst();
            var pair = catalog.opposite(only).filter(o -> Math.abs(o.pk() - only.pk()) < 0.5);
            if (pair.isPresent()) {
                pkList(ctx, roadKey, pk, Direction.BOTH, 0, List.of(only, pair.get()));
                return;
            }
        }
        if (found.size() == 1) {
            if (distance > 0.5) {
                ctx.note = t.get("search.closest", t.pk(pk));
            }
            showCamera(ctx, found.getFirst());
            return;
        }
        pkList(ctx, roadKey, pk, direction, 0, found);
    }

    /** Cámaras empatadas en el PK más próximo (para la paginación). */
    private void pkList(Ctx ctx, String roadKey, double pk, Direction d, int page) throws Exception {
        pkList(ctx, roadKey, pk, d, page, feeds.cameras().closestByPk(roadKey, pk, d));
    }

    /** Lista de cámaras de un mismo PK entre las que elegir. */
    private void pkList(Ctx ctx, String roadKey, double pk, Direction d, int page, List<Camera> list) throws Exception {
        if (list.isEmpty()) {
            roadRanges(ctx, roadKey);
            return;
        }
        String title = ctx.t.get("search.choose", Views.html(list.getFirst().road()), ctx.t.pk(pk));
        String key = String.valueOf(pk);
        chooseCamera(ctx, list, "pk:" + roadKey + ":" + key + ":" + d.name() + ":", page, "road:" + roadKey, title);
    }

    /**
     * Lista paginada de cámaras con el botón de álbum; con una sola cámara, la muestra directamente.
     *
     * @param pagePrefix acción de las páginas (también es el destino de «Atrás» tras el álbum)
     * @param backAction destino de «Atrás»
     * @param title      texto del mensaje
     */
    private void chooseCamera(Ctx ctx, List<Camera> list, String pagePrefix, int page, String backAction, String title)
            throws Exception {
        if (list.size() == 1) {
            showCamera(ctx, list.getFirst());
            return;
        }
        albumAction(ctx, list, 0); // Lista del botón de álbum (con su versión).
        ctx.s.albumBack = pagePrefix + page;
        var keyboard = new Keyboard();
        for (Camera c : page(list, page, 8)) {
            keyboard.row(Views.shorten(ctx.v.cameraButton(c), 60), "cam:" + c.id());
        }
        pager(ctx, keyboard, pagePrefix, page, list.size(), 8);
        keyboard.row(ctx.t.get("btn.album", Math.min(list.size(), 10)), albumAction(ctx, list, 0));
        keyboard.add(back(ctx, backAction).rows().getFirst());
        out.text(ctx.target, title, keyboard);
    }

    // ================================================================ Ficha de cámara

    /**
     * Teclado de una cámara: PK anterior y siguiente, imagen (actualizar, otro sentido), herramientas (mapa,
     * incidencias) y navegación general. Como mucho dos botones de texto largo por fila, para que ninguno se recorte en
     * un móvil, y solo los botones que llevan a algún sitio.
     */
    private Keyboard cameraKeyboard(Ctx ctx, Camera c) {
        var t = ctx.t;
        var catalog = feeds.cameras();
        boolean saved = users.favorites(ctx.user).stream().anyMatch(f -> f.camera().equals(c.id()));
        var navigation = new ArrayList<Button>();
        catalog.step(c, -1).ifPresent(p -> navigation.add(Button.of(t.get("btn.prevPk", t.pk(p.pk())), "pv:" + c.id())));
        catalog.step(c, 1).ifPresent(n -> navigation.add(Button.of(t.get("btn.nextPk", t.pk(n.pk())), "nx:" + c.id())));
        var view = new ArrayList<Button>();
        view.add(Button.of(t.get("btn.refresh"), "cam:" + c.id()));
        if (catalog.opposite(c).isPresent()) {
            view.add(Button.of(t.get("btn.opposite"), "op:" + c.id()));
        }
        var tools = new ArrayList<Button>();
        tools.add(Button.of(t.get("btn.map"), "map:" + c.id()));
        tools.add(Button.of(t.get("btn.cameraIncidents"), "inc5:" + c.id()));
        String back = c.hasPk() && catalog.hasRoad(c.road())
                ? "rng:" + Roads.key(c.road()) + ":" + (int) Math.floor(c.pk() / RANGE_SIZE) * RANGE_SIZE
                : "types";
        return new Keyboard().add(navigation).add(view).add(tools)
                .row(t.get(saved ? "btn.saved" : "btn.save"), "fav+:" + c.id())
                .row(t.get("btn.back"), back, t.get("btn.home"), "menu");
    }

    /**
     * Pie de foto de una cámara con las incidencias que la afectan (a menos de 5 km de su tramo o en su mismo tramo de
     * PK) y la nota pendiente del contexto.
     */
    private String caption(Ctx ctx, Camera c, Snapshot snapshot) {
        var near = feeds.incidentsAround(c, CAMERA_INCIDENT_RADIUS_KM);
        String caption = ctx.v.caption(c, snapshot.capturedAt(), snapshot.fallback(), near,
                feeds.updated(TrafficSource.INCIDENTS), ctx.passenger());
        return ctx.note.isEmpty() ? caption : ctx.note + "\n" + caption;
    }

    /** Muestra una cámara usando la imagen en caché. */
    private void showCamera(Ctx ctx, Camera c) throws Exception {
        showCamera(ctx, c, false);
    }

    /** @param refresh el usuario pulsó «Actualizar»: se pregunta al servidor si hay una imagen más reciente */
    private void showCamera(Ctx ctx, Camera c, boolean refresh) throws Exception {
        if (ctx.needsConsent()) {
            askPassenger(ctx, "cam:" + c.id());
            return;
        }
        out.typing(ctx.target.chatId(), "upload_photo");
        Snapshot snapshot;
        try {
            snapshot = images.image(c, refresh);
        } catch (Exception e) {
            log.debug("Imagen no disponible ({}): {}", c.id(), e.toString());
            var keyboard = new Keyboard().row(ctx.t.get("btn.retry"), "cam:" + c.id());
            feeds.cameras().near(c.point(), 15, Direction.BOTH).stream()
                    .filter(o -> !o.id().equals(c.id())).findFirst()
                    .ifPresent(o -> keyboard.row(ctx.t.get("btn.nearbyCamera", ctx.v.cameraButton(o)), "cam:" + o.id()));
            String back = c.hasPk() && feeds.cameras().hasRoad(c.road())
                    ? "rng:" + Roads.key(c.road()) + ":" + (int) Math.floor(c.pk() / RANGE_SIZE) * RANGE_SIZE
                    : "types";
            keyboard.add(back(ctx, back).rows().getFirst());
            out.text(ctx.target.photo() ? ctx.target.asNew() : ctx.target,
                    ctx.t.get("camera.unavailable", ctx.v.cameraTitle(c)), keyboard);
            return;
        }
        if (ctx.needsConsent()) {
            // Empezó a desplazarse mientras se descargaba la imagen.
            askPassenger(ctx, "cam:" + c.id());
            return;
        }
        out.photo(ctx.target, snapshot.jpeg(), caption(ctx, c, snapshot), cameraKeyboard(ctx, c));
    }

    /**
     * Acciones sobre una cámara: verla, anterior o siguiente, sentido contrario, mapa, guardar e incidencias cercanas.
     *
     * @param kind acción ({@code cam}, {@code nx}, {@code pv}, {@code op}, {@code map}, {@code fav+} o {@code inc5})
     * @param id   identificador de la cámara
     */
    private void cameraAction(Ctx ctx, String kind, String id) throws Exception {
        Optional<Camera> found = feeds.cameras().get(id);
        if (found.isEmpty()) {
            ctx.toast = ctx.t.get("toast.cameraGone");
            roadGroups(ctx);
            return;
        }
        Camera c = found.get();
        switch (kind) {
            // Pulsado desde la propia foto de la cámara: es el botón «Actualizar».
            case "cam" -> showCamera(ctx, c, ctx.target.photo());
            case "nx", "pv" -> {
                var next = feeds.cameras().step(c, kind.equals("nx") ? 1 : -1);
                if (next.isPresent()) {
                    showCamera(ctx, next.get());
                } else {
                    ctx.toast = ctx.t.get(kind.equals("nx") ? "toast.lastCamera" : "toast.firstCamera");
                }
            }
            case "op" -> {
                var opposite = feeds.cameras().opposite(c);
                if (opposite.isPresent()) {
                    showCamera(ctx, opposite.get());
                } else {
                    ctx.toast = ctx.t.get("toast.noOpposite");
                }
            }
            case "map" -> out.api().call("sendVenue", Map.of("chat_id", ctx.target.chatId(),
                    "latitude", c.point().lat(), "longitude", c.point().lon(),
                    "title", ctx.v.cameraButton(c),
                    "address", venueAddress(ctx, c),
                    "reply_markup", new Keyboard().row(ctx.t.get("btn.backToCamera"), "cam:" + c.id(),
                            ctx.t.get("btn.home"), "menu").markup(plainFilter(ctx))));
            case "fav+" -> {
                boolean exists = users.favorites(ctx.user).stream().anyMatch(f -> f.camera().equals(c.id()));
                if (exists) {
                    ctx.toast = ctx.t.get("toast.alreadySaved");
                } else {
                    users.addFavorite(ctx.user, Messenger.stripEmoji(ctx.v.cameraButton(c)), c.id(),
                            Roads.key(c.road()), c.hasPk() ? c.pk() : 0, c.hasPk() ? c.pk() : 0);
                    ctx.toast = ctx.t.get("toast.saved");
                    try {
                        out.api().call("editMessageReplyMarkup", Map.of("chat_id", ctx.target.chatId(),
                                "message_id", ctx.target.messageId(),
                                "reply_markup", cameraKeyboard(ctx, c).markup(plainFilter(ctx))));
                    } catch (TelegramClient.TelegramException ignored) {
                        // El botón se actualizará la próxima vez que se abra la cámara.
                    }
                }
            }
            case "inc5" -> {
                ctx.s.location = c.point();
                ctx.s.nearBack = "cam:" + c.id();
                incidents(new Ctx(ctx.user, ctx.target.asNew(), ctx.prefs, null), "n", "", 0);
            }
            default -> showCamera(ctx, c);
        }
    }

    /** Texto de la «dirección» del mapa de una cámara: sentido y provincia, sin emojis ni HTML. */
    private static String venueAddress(Ctx ctx, Camera c) {
        String address = Messenger.stripEmoji(ctx.v.cameraDirection(c) + " · " + Roads.titleCase(c.province()))
                .replaceAll("<[^>]+>", "").replaceAll("^\\s*·\\s*|\\s*·\\s*$", "").strip();
        return address.isEmpty() ? c.source() : address;
    }

    /** Transformación de los textos de botones según la lectura simplificada del usuario. */
    private static UnaryOperator<String> plainFilter(Ctx ctx) {
        return ctx.prefs.plainText() ? Messenger::plainLabel : s -> s;
    }

    /**
     * Guarda la lista de cámaras de la pantalla actual para el botón de álbum y devuelve la acción de ese botón, con la
     * versión de la lista. Si la lista no ha cambiado, conserva la versión (los botones ya enviados siguen valiendo).
     */
    private String albumAction(Ctx ctx, List<Camera> cameras, int offset) {
        if (!cameras.equals(ctx.s.album)) {
            ctx.s.album = cameras;
            ctx.s.albumSeq++;
        }
        return "album:" + offset + ":" + ctx.s.albumSeq;
    }

    /**
     * Envía hasta 10 cámaras como álbum. Telegram no admite botones en los álbumes, así que después se envía un
     * mensaje breve con «Atrás» y «Menú» para no obligar a volver a mensajes anteriores.
     */
    private void album(Ctx ctx, List<Camera> cameras, String pendingAction) throws Exception {
        album(ctx, cameras, pendingAction, 0);
    }

    /**
     * Envía las cámaras {@code offset … offset + 9} de la lista como álbum (Telegram admite 10 fotos por álbum). Si
     * quedan más, el mensaje de navegación ofrece «Siguientes», que envía el bloque siguiente.
     *
     * @param pendingAction acción que se repite si hay que confirmar antes el modo acompañante
     * @param offset        posición de la primera cámara de este bloque
     */
    private void album(Ctx ctx, List<Camera> cameras, String pendingAction, int offset) throws Exception {
        String nextAction = albumAction(ctx, cameras, offset + 10); // Para «Siguientes», venga de donde venga.
        var navigation = new Keyboard();
        String retry = offset == 0 ? pendingAction : "album:" + offset;
        if (ctx.needsConsent()) {
            askPassenger(ctx, retry);
            return;
        }
        if (offset >= cameras.size()) {
            out.text(ctx.target.asNew(), ctx.t.get("album.empty"), back(ctx, ctx.s.albumBack));
            return;
        }
        int end = Math.min(cameras.size(), offset + 10);
        out.typing(ctx.target.chatId(), "upload_photo");
        var items = new ArrayList<AlbumItem>();
        int failed = 0;
        for (Camera c : cameras.subList(offset, end)) {
            try {
                Snapshot snapshot = images.image(c);
                items.add(new AlbumItem(snapshot.jpeg(), caption(ctx, c, snapshot)));
            } catch (Exception e) {
                failed++;
            }
        }
        if (ctx.needsConsent()) {
            // Empezó a desplazarse mientras se descargaban las imágenes.
            askPassenger(ctx, retry);
            return;
        }
        if (!items.isEmpty()) {
            out.album(ctx.target, items);
        }
        var note = new ArrayList<String>();
        note.add(ctx.t.get("album.sent", items.size()));
        if (failed > 0) {
            note.add(ctx.t.get("album.failed", failed));
        }
        if (cameras.size() > 10) {
            note.add(ctx.t.get("album.range", offset + 1, end, cameras.size()));
        }
        if (end < cameras.size()) {
            navigation.row(ctx.t.get("btn.albumNext", Math.min(10, cameras.size() - end)), nextAction);
        }
        navigation.add(back(ctx, ctx.s.albumBack).rows().getFirst());
        out.text(ctx.target.asNew(), String.join("\n", note), navigation);
    }

    /** Guarda en favoritos el tramo de 50 km que empieza en el PK {@code lo}. */
    private void saveSegment(Ctx ctx, String roadKey, int lo) throws Exception {
        var cameras = feeds.cameras().road(roadKey);
        String name = cameras.isEmpty() ? roadKey : cameras.getFirst().road();
        users.addFavorite(ctx.user, name + " · PK " + lo + "–" + (lo + RANGE_SIZE), "", roadKey, lo, lo + RANGE_SIZE);
        ctx.toast = ctx.t.get("toast.segmentSaved");
    }

    // ================================================================ Ubicación

    /**
     * Pide una ubicación con un teclado de respuesta («Enviar mi ubicación», «Atrás», «Menú»).
     *
     * @param purpose {@code near}, {@code route-origin} o {@code route-destination}
     */
    private void askLocation(Ctx ctx, String purpose) throws Exception {
        ctx.s.prompt = purpose.equals("near") ? "" : purpose;
        String key = switch (purpose) {
            case "route-origin" -> "route.origin";
            case "route-destination" -> "route.destination";
            default -> "location.ask";
        };
        var label = plainFilter(ctx);
        var buttons = new ArrayList<Map<String, Object>>();
        if (!purpose.equals("route-destination")) {
            buttons.add(Map.of("text", label.apply(ctx.t.get("btn.sendLocation")), "request_location", true));
        }
        if (buttons.isEmpty()) {
            // Destino de la ruta: «Atrás» vuelve a elegir el origen.
            out.text(ctx.target.asNew(), ctx.t.get(key), back(ctx, "route"));
            return;
        }
        if (purpose.equals("route-origin")) {
            ctx.s.locationBack = "menu";
        }
        // Un teclado de respuesta no admite botones en línea: «Atrás» y «Menú» se añaden como botones de texto.
        var keyboard = List.of(buttons, List.<Map<String, Object>>of(Map.of("text", label.apply(ctx.t.get("btn.back"))),
                Map.of("text", label.apply(ctx.t.get("btn.home")))));
        out.request(ctx.target.asNew(), ctx.t.get(key), Map.of("keyboard", keyboard,
                "resize_keyboard", true, "one_time_keyboard", true,
                "input_field_placeholder", ctx.t.get("location.placeholder")));
    }

    /** Ubicación recibida, según la pregunta pendiente. */
    private void location(Ctx ctx, GeoPoint point) throws Exception {
        location(ctx, point, ctx.s.prompt);
    }

    /** Ubicación recibida: origen o destino de una ruta o, por defecto, búsqueda de lo que hay cerca. */
    private void location(Ctx ctx, GeoPoint point, String prompt) throws Exception {
        ctx.s.prompt = "";
        switch (prompt) {
            case "route-origin" -> {
                ctx.s.routeOrigin = point;
                askLocation(ctx, "route-destination");
            }
            case "route-destination" -> {
                if (ctx.s.routeOrigin == null) {
                    routeStart(ctx);
                } else {
                    route(ctx, new Corridor(ctx.s.routeOrigin, point, ROUTE_WIDTH_KM));
                }
            }
            default -> {
                ctx.s.location = point;
                nearby(ctx, point);
            }
        }
    }

    /** Resumen de lo que hay cerca de un punto: semáforo, incidencias por tipo y cámaras más cercanas. */
    private void nearby(Ctx ctx, GeoPoint point) throws Exception {
        if (!catalogReady(ctx)) {
            return;
        }
        var t = ctx.t;
        int radius = ctx.prefs.radiusKm();
        var cameras = feeds.cameras().closest(point, ctx.prefs.cameraCount(), ctx.prefs.direction());
        var incidents = feeds.incidentsNear(point, radius);
        albumAction(ctx, cameras, 0); // Lista del botón de álbum (con su versión).
        ctx.s.nearCameras = cameras;
        ctx.s.nearSeq++;
        ctx.s.albumBack = "near";
        ctx.s.nearBack = "near";
        var lines = new ArrayList<String>();
        lines.add(t.get("near.title", ctx.v.age(feeds.updated(TrafficSource.INCIDENTS))));
        lines.add(ctx.v.levelLine(incidents, feeds.updated(TrafficSource.INCIDENTS), "scope.radius", radius));
        if (!incidents.isEmpty()) {
            lines.add(ctx.v.breakdown(incidents));
        }
        if (Views.outsideDgtCoverage(point)) {
            lines.add(t.get("coverage.notice"));
        }
        lines.add("");
        lines.add(t.get("near.cameras"));
        var keyboard = new Keyboard();
        for (Camera c : cameras) {
            // Ya están ordenadas de más cerca a más lejos: no hace falta numerarlas.
            String distance = t.get("distance.km", t.number(point.distanceKm(c.point())));
            keyboard.row(ctx.v.cameraButton(c) + " · " + distance, "cam:" + c.id());
        }
        if (cameras.isEmpty()) {
            lines.add(t.get("near.none"));
        }
        var row = new ArrayList<Button>();
        if (cameras.size() > 1) {
            row.add(Button.of(t.get("btn.album", cameras.size()), albumAction(ctx, cameras, 0)));
        }
        if (!incidents.isEmpty()) {
            row.add(Button.of(t.get("btn.nearIncidents", incidents.size()), "in:0"));
        }
        keyboard.add(row);
        if (!cameras.isEmpty()) {
            keyboard.row(t.get("btn.saveToGroup"), "ng:" + ctx.s.nearSeq);
        }
        keyboard.row(t.get("btn.panels"), "panels", t.get("btn.home"), "menu");
        out.text(ctx.target, String.join("\n", lines), keyboard);
    }

    /** Paneles de mensaje variable con texto activo cerca. */
    private void panels(Ctx ctx) throws Exception {
        if (ctx.s.location == null) {
            askLocation(ctx, "near");
            return;
        }
        var list = feeds.panelsNear(ctx.s.location, Math.max(ctx.prefs.radiusKm(), 10), 8);
        var body = new StringBuilder(ctx.t.get("panels.title", ctx.v.age(feeds.updated(TrafficSource.PANELS))));
        if (list.isEmpty()) {
            body.append("\n\n").append(ctx.t.get("panels.none"));
        }
        list.forEach(p -> body.append("\n\n").append(ctx.v.panel(p)));
        out.text(ctx.target, body.toString(), back(ctx, ctx.s.nearBack));
    }

    // ================================================================ Incidencias

    /** Menú de incidencias con el recuento por tipo. */
    private void incidentMenu(Ctx ctx) throws Exception {
        var t = ctx.t;
        var all = feeds.incidents();
        String text = t.get("incidents.menu", t.integer(all.size()), ctx.v.age(feeds.updated(TrafficSource.INCIDENTS)))
                + (all.isEmpty() ? "" : "\n" + ctx.v.breakdown(all));
        out.text(ctx.target, text, new Keyboard()
                .row(t.get("btn.byLocation"), "loc:inc", t.get("btn.winter"), "iw:0")
                .row(t.get("btn.byProvince"), "iprov:0", t.get("btn.byRoad"), "iroads:0")
                .row(t.get("btn.search"), "isearch")
                .add(back(ctx, "menu").rows().getFirst()));
    }

    /** Provincias con incidencias, en orden alfabético español. */
    private void provinces(Ctx ctx, int page) throws Exception {
        var counts = new TreeMap<String, Integer>(java.text.Collator.getInstance(Locale.of("es")));
        feeds.incidents().stream().map(i -> Roads.titleCase(i.province())).filter(p -> !p.isBlank())
                .forEach(p -> counts.merge(p, 1, Integer::sum));
        var names = new ArrayList<>(counts.keySet());
        var buttons = page(names, page, 18).stream()
                .map(p -> Button.of(p + " (" + counts.get(p) + ")", "ip:" + Views.shorten(p, 40) + ":0"))
                .toList();
        var keyboard = new Keyboard().grid(buttons, 2);
        pager(ctx, keyboard, "iprov:", page, names.size(), 18);
        keyboard.add(back(ctx, "inc").rows().getFirst());
        out.text(ctx.target, ctx.t.get("incidents.provinces", names.size()), keyboard);
    }

    /** Carreteras con incidencias, de más a menos afectada. */
    private void incidentRoads(Ctx ctx, int page) throws Exception {
        Map<String, Long> counts = feeds.incidents().stream().filter(i -> !i.road().isBlank())
                .collect(Collectors.groupingBy(Incident::road, Collectors.counting()));
        var names = counts.keySet().stream()
                .sorted(Comparator.comparing((String r) -> -counts.get(r)).thenComparing(Roads.NATURAL))
                .toList();
        var buttons = page(names, page, 18).stream()
                .map(r -> Button.of(r + " (" + counts.get(r) + ")", "ir:" + Roads.key(r) + ":0"))
                .toList();
        var keyboard = new Keyboard().grid(buttons, 3);
        pager(ctx, keyboard, "iroads:", page, names.size(), 18);
        keyboard.add(back(ctx, "inc").rows().getFirst());
        out.text(ctx.target, ctx.t.get("incidents.roads", names.size()), keyboard);
    }

    /** Busca incidencias por carretera o provincia (con o sin tildes; basta el principio del nombre). */
    private void incidentSearch(Ctx ctx, String text) throws Exception {
        String key = Roads.key(text);
        if (feeds.incidents().stream().anyMatch(i -> Roads.key(i.road()).equals(key))) {
            incidents(ctx, "r", key, 0);
            return;
        }
        String folded = Roads.fold(text);
        var province = feeds.incidents().stream().map(i -> Roads.titleCase(i.province()))
                .filter(p -> Roads.fold(p).equals(folded) || Roads.fold(p).startsWith(folded) && folded.length() >= 3)
                .findFirst();
        if (province.isPresent()) {
            incidents(ctx, "p", province.get(), 0);
            return;
        }
        ctx.s.prompt = "incident-search";
        out.text(ctx.target, ctx.t.get("incidents.notFound", Views.html(Views.shorten(text, 40))), back(ctx, "inc"));
    }

    /** Incidencia de vialidad invernal (nieve, hielo, cadenas). */
    private static boolean isWinter(Incident i) {
        return i.type() == IncidentType.WINTER
                || i.details().stream().anyMatch(d -> d.toLowerCase(Locale.ROOT).matches(".*(snow|chain|frost|icy|blackice|freezing).*|ice"));
    }

    /**
     * Lista paginada de incidencias.
     *
     * @param mode {@code n} cerca de la última ubicación, {@code p} provincia, {@code r} carretera, {@code w} invernal
     */
    private void incidents(Ctx ctx, String mode, String filter, int page) throws Exception {
        var t = ctx.t;
        GeoPoint origin = mode.equals("n") ? ctx.s.location : null;
        if (mode.equals("n") && origin == null) {
            askLocation(ctx, "near");
            return;
        }
        List<Incident> list = switch (mode) {
            case "n" -> feeds.incidentsNear(origin, ctx.prefs.radiusKm());
            case "p" -> feeds.incidents().stream().filter(i -> Roads.fold(Roads.titleCase(i.province()))
                    .equals(Roads.fold(filter))).sorted(byImpact()).toList();
            case "f" -> {
                var favorites = users.favorites(ctx.user);
                yield feeds.incidents().stream().filter(i -> favorites.stream().anyMatch(f -> affects(f, i)))
                        .sorted(byImpact()).toList();
            }
            case "r" -> feeds.incidents().stream().filter(i -> Roads.key(i.road()).equals(filter))
                    .sorted(Comparator.comparingDouble(Incident::lowPk)).toList();
            default -> feeds.incidents().stream().filter(BotController::isWinter).sorted(byImpact()).toList();
        };
        String title = switch (mode) {
            case "n" -> t.get("incidents.titleNear", ctx.prefs.radiusKm());
            case "p" -> t.get("incidents.titleProvince", Views.html(filter));
            case "r" -> t.get("incidents.titleRoad", Views.html(list.isEmpty() ? filter : list.getFirst().road()));
            case "f" -> t.get("incidents.titleFavorites");
            default -> t.get("incidents.titleWinter");
        };
        var lines = new ArrayList<String>();
        lines.add(title + " · " + t.get("data.updated", ctx.v.age(feeds.updated(TrafficSource.INCIDENTS))));
        lines.add(ctx.v.levelLine(list, feeds.updated(TrafficSource.INCIDENTS), "scope.none"));
        if (!list.isEmpty()) {
            lines.add(ctx.v.breakdown(list));
        }
        for (Incident i : page(list, page, 5)) {
            lines.add("");
            lines.add(ctx.v.incidentCard(i, origin));
        }
        if (list.isEmpty()) {
            lines.add("");
            lines.add(t.get(mode.equals("w") ? "incidents.noneWinter" : "incidents.none"));
        }
        if (mode.equals("w") || mode.equals("p")) {
            lines.add("");
            lines.add(t.get("coverage.short"));
        }
        var keyboard = new Keyboard();
        String prefix = switch (mode) {
            case "n" -> "in:";
            case "p" -> "ip:" + filter + ":";
            case "r" -> "ir:" + filter + ":";
            case "f" -> "if:";
            default -> "iw:";
        };
        pager(ctx, keyboard, prefix, page, list.size(), 5);
        if (mode.equals("r") && feeds.cameras().hasRoad(filter)) {
            keyboard.row(t.get("btn.roadCameras"), "road:" + filter);
        }
        String backAction = switch (mode) {
            case "n" -> ctx.s.nearBack;
            case "p" -> "iprov:0";
            case "r" -> "iroads:0";
            case "f" -> "favs:0";
            default -> "inc";
        };
        keyboard.add(back(ctx, backAction).rows().getFirst());
        out.text(ctx.target, String.join("\n", lines), keyboard);
    }

    /** Orden de presentación: primero las de mayor impacto y, dentro de cada tipo, por carretera y PK. */
    private static Comparator<Incident> byImpact() {
        return Comparator.comparing(Incident::type).thenComparing(Incident::road, Roads.NATURAL)
                .thenComparingDouble(Incident::lowPk);
    }

    // ================================================================ Favoritos

    /** Lista de favoritos con sus botones para abrir, renombrar y eliminar. */
    private void favorites(Ctx ctx, int page) throws Exception {
        var t = ctx.t;
        var list = users.favorites(ctx.user);
        if (list.isEmpty()) {
            out.text(ctx.target, t.get("favorites.empty"), new Keyboard()
                    .row(t.get("btn.cameras"), "types", t.get("btn.near"), "loc:favs:0")
                    .row(t.get("btn.home"), "menu"));
            return;
        }
        var keyboard = new Keyboard();
        // Primero los grupos, plegados («📁 Trabajo · 3»); después los favoritos sin grupo. Todos se paginan juntos,
        // de modo que el teclado no crece aunque haya muchos grupos.
        var entries = new ArrayList<Object>(users.groups(ctx.user));
        entries.addAll(list.stream().filter(f -> !f.grouped()).toList());
        for (Object entry : page(entries, page, 8)) {
            if (entry instanceof UserRepository.Group g) {
                keyboard.row(t.get("btn.group", Views.shorten(g.name(), MAX_GROUP_NAME), g.favorites()), "fg:" + g.id());
            } else if (entry instanceof Favorite f) {
                keyboard.row((f.isSegment() ? "🛣️ " : "📷 ") + Views.shorten(f.label(), 40), "fo:" + f.id(),
                        "✏️", "fe:" + f.id(), "🗑", "fd:" + f.id()).together();
            }
        }
        pager(ctx, keyboard, "favs:", page, entries.size(), 8);
        if (list.size() > 1) {
            keyboard.row(t.get("btn.viewAll"), "fall");
        }
        keyboard.row(t.get("btn.alerts"), "alerts", t.get("btn.home"), "menu");
        out.text(ctx.target, t.get("favorites.title", list.size()), keyboard);
    }

    /** Cámaras de los favoritos indicados (los tramos se expanden en sus cámaras), sin repetir. */
    private List<Camera> expand(long user, List<Long> ids) {
        var cameras = new LinkedHashMap<String, Camera>();
        var catalog = feeds.cameras();
        for (Favorite f : users.favorites(user)) {
            if (!ids.contains(f.id())) {
                continue;
            }
            if (f.isSegment()) {
                catalog.range(f.road(), f.lo(), f.hi(), Direction.BOTH).forEach(c -> cameras.put(c.id(), c));
            } else {
                catalog.get(f.camera()).ifPresent(c -> cameras.put(c.id(), c));
            }
        }
        return List.copyOf(cameras.values());
    }

    /** Abre un favorito: cámara o tramo. */
    private void openFavorite(Ctx ctx, long id, int page) throws Exception {
        var favorite = users.favorite(ctx.user, id);
        if (favorite.isEmpty()) {
            favorites(ctx, 0);
            return;
        }
        var cameras = expand(ctx.user, List.of(id));
        if (cameras.isEmpty()) {
            ctx.toast = ctx.t.get("toast.cameraGone");
            return;
        }
        chooseCamera(ctx, cameras, "fo:" + id + ":", page, "favs:0",
                ctx.t.get("favorites.segment", Views.html(favorite.get().label()), cameras.size()));
    }

    /** Pide el nuevo nombre de un favorito. */
    private void askRename(Ctx ctx, long id) throws Exception {
        var favorite = users.favorite(ctx.user, id);
        if (favorite.isEmpty()) {
            favorites(ctx, 0);
            return;
        }
        ctx.s.prompt = "rename";
        ctx.s.promptArg = String.valueOf(id);
        out.text(ctx.target, ctx.t.get("favorites.renamePrompt", Views.html(favorite.get().label())),
                back(ctx, "fe:" + id));
    }

    /** Renombra un favorito (sin caracteres de control y con 40 caracteres como máximo). */
    private void renameFavorite(Ctx ctx, long id, String label) throws Exception {
        String clean = label.replaceAll("[\\p{Cntrl}]", "").strip();
        if (!clean.isEmpty()) {
            users.renameFavorite(ctx.user, id, Views.shorten(clean, 40));
        }
        editFavorite(ctx, id);
    }

    /** Ficha de un favorito: su grupo y los botones para renombrarlo, moverlo de grupo o eliminarlo. */
    private void editFavorite(Ctx ctx, long id) throws Exception {
        var t = ctx.t;
        var favorite = users.favorite(ctx.user, id);
        if (favorite.isEmpty()) {
            favorites(ctx, 0);
            return;
        }
        var f = favorite.get();
        var g = f.grouped() ? users.group(ctx.user, f.group()) : Optional.<UserRepository.Group>empty();
        String groupName = g.map(x -> Views.html(x.name())).orElse(t.get("favorites.noGroup"));
        out.text(ctx.target, t.get("favorites.edit", Views.html(f.label()), groupName), new Keyboard()
                .row(t.get("btn.renameFavorite"), "fr:" + id, t.get("btn.moveToGroup"), "fgm:" + id)
                .row(t.get("btn.remove"), "fd:" + id)
                .add(back(ctx, g.map(x -> "fg:" + x.id()).orElse("favs:0")).rows().getFirst()));
    }

    /** Paso 1 de «Guardar en un grupo»: marcar las cámaras cercanas que se quieren guardar. */
    private void groupPickCameras(Ctx ctx) throws Exception {
        var t = ctx.t;
        if (ctx.s.nearCameras.isEmpty()) {
            askLocation(ctx, "near");
            return;
        }
        var keyboard = new Keyboard();
        for (Camera c : ctx.s.nearCameras) {
            boolean on = ctx.s.groupCameras.contains(c.id());
            keyboard.row((on ? ctx.mark(true) : "⬜ ") + ctx.v.cameraButton(c), "ngt:" + c.id() + ":" + ctx.s.nearSeq);
        }
        if (!ctx.s.groupCameras.isEmpty()) {
            keyboard.row(t.get("btn.continue"), "ngc");
        }
        keyboard.add(back(ctx, "near").rows().getFirst());
        out.text(ctx.target, t.get("groups.pick"), keyboard);
    }

    /**
     * Comprueba si un botón pertenece a una búsqueda «Cerca de mí» anterior a la última. Si es así, avisa con una
     * notificación y muestra la lista actual, en lugar de actuar sobre cámaras distintas de las que el usuario veía.
     *
     * @param a acción partida por «:», con la versión de la lista en la posición 1 (si la lleva)
     * @return {@code true} si el botón estaba caducado
     */
    private boolean staleNearList(Ctx ctx, String[] a) throws Exception {
        if (a.length > 1 && !a[1].equals(String.valueOf(ctx.s.nearSeq))) {
            ctx.toast = ctx.t.get("toast.staleList");
            if (ctx.s.nearCameras.isEmpty()) {
                askLocation(ctx, "near");
            } else {
                nearby(ctx, ctx.s.location);
            }
            return true;
        }
        return false;
    }

    /** Marca o desmarca una cámara para guardarla en un grupo. */
    private void toggleGroupCamera(Ctx ctx, String id) throws Exception {
        var selected = new ArrayList<>(ctx.s.groupCameras);
        if (!selected.remove(id)) {
            selected.add(id);
        }
        ctx.s.groupCameras = List.copyOf(selected);
        groupPickCameras(ctx);
    }

    /**
     * Paso 2: elegir el grupo. Ofrece los grupos del usuario, los nombres habituales que aún no tiene (casa, trabajo,
     * universidad) y escribir otro nombre. Sirve tanto para las cámaras cercanas marcadas como para mover un favorito.
     */
    private void groupChoose(Ctx ctx, int page) throws Exception {
        var t = ctx.t;
        long favoriteId = ctx.s.groupFavorite;
        var favorite = favoriteId == 0 ? Optional.<Favorite>empty() : users.favorite(ctx.user, favoriteId);
        if (favoriteId == 0 && ctx.s.groupCameras.isEmpty()) {
            groupPickCameras(ctx);
            return;
        }
        // Un favorito pertenece a un solo grupo: si alguna cámara marcada ya está en otro, se avisa de que se moverá.
        long moving = favoriteId != 0 ? 0 : users.favorites(ctx.user).stream()
                .filter(f -> f.grouped() && ctx.s.groupCameras.contains(f.camera())).count();
        if (favoriteId != 0 && favorite.isEmpty()) {
            favorites(ctx, 0);
            return;
        }
        long current = favorite.map(Favorite::group).orElse(0L);
        var groups = users.groups(ctx.user);
        var keyboard = new Keyboard();
        var others = groups.stream().filter(g -> g.id() != current).toList();
        keyboard.grid(page(others, page, GROUPS_PER_PAGE).stream()
                .map(g -> Button.of("📁 " + Views.shorten(g.name(), MAX_GROUP_NAME), "gpk:" + g.id())).toList(), 2);
        pager(ctx, keyboard, "gch:", page, others.size(), GROUPS_PER_PAGE);
        var suggestions = new ArrayList<Button>();
        for (int i = 1; i <= 3; i++) {
            String name = t.get("group.name." + i);
            if (groups.stream().noneMatch(g -> Roads.fold(g.name()).equals(Roads.fold(name)))) {
                suggestions.add(Button.of(t.get("group.suggest." + i), "gps:" + i));
            }
        }
        keyboard.add(suggestions);
        keyboard.row(t.get("btn.newGroup"), "gpt");
        if (current != 0) {
            keyboard.row(t.get("btn.noGroup"), "gp0");
        }
        String what = favorite.map(f -> t.get("groups.chooseFavorite", Views.html(f.label())))
                .orElse(ctx.v.count(ctx.s.groupCameras.size(), "groups.cameras"));
        if (moving > 0) {
            what += "\n" + t.get("groups.willMove", moving);
        }
        keyboard.add(back(ctx, favoriteId == 0 ? "ngl" : "fe:" + favoriteId).rows().getFirst());
        out.text(ctx.target, t.get("groups.choose", what), keyboard);
    }

    /**
     * Aplica el grupo elegido: guarda las cámaras marcadas como favoritos de ese grupo (las que ya lo eran se mueven a
     * él) o mueve el favorito que se estaba editando. Con {@code groupId = 0} el favorito queda sin grupo.
     */
    private void applyGroup(Ctx ctx, long groupId) throws Exception {
        var t = ctx.t;
        long favoriteId = ctx.s.groupFavorite;
        if (favoriteId != 0) {
            users.setFavoriteGroup(ctx.user, favoriteId, groupId);
            ctx.s.groupFavorite = 0;
            if (groupId == 0) {
                ctx.toast = t.get("toast.leftGroup");
                editFavorite(ctx, favoriteId);
                return;
            }
        } else {
            if (groupId == 0 || ctx.s.groupCameras.isEmpty()) {
                groupPickCameras(ctx);
                return;
            }
            // Se resuelven contra el catálogo actual y se guardan en una sola operación.
            var catalog = feeds.cameras();
            var batch = new ArrayList<UserRepository.NewFavorite>();
            int missing = 0;
            for (String id : ctx.s.groupCameras) {
                var camera = catalog.get(id);
                if (camera.isEmpty()) {
                    missing++;
                    continue;
                }
                Camera c = camera.get();
                batch.add(new UserRepository.NewFavorite(Messenger.stripEmoji(ctx.v.cameraButton(c)), c.id(),
                        Roads.key(c.road()), c.hasPk() ? c.pk() : 0));
            }
            var saved = users.saveToGroup(ctx.user, batch, groupId);
            ctx.s.groupCameras = List.of();
            String name = users.group(ctx.user, groupId).map(UserRepository.Group::name).orElse("");
            var toast = new StringBuilder(t.get("toast.savedToGroupCount", saved.added() + saved.moved(), name));
            if (saved.moved() > 0) {
                toast.append(" · ").append(t.get("toast.movedFromGroup", saved.moved()));
            }
            if (missing > 0) {
                toast.append(" · ").append(t.get("toast.unavailable", missing));
            }
            ctx.toast = toast.toString();
            group(ctx, groupId, 0);
            return;
        }
        users.group(ctx.user, groupId).ifPresent(g -> ctx.toast = t.get("toast.savedToGroup", g.name()));
        group(ctx, groupId, 0);
    }

    /** Favoritos (identificadores) de un grupo del usuario. */
    private List<Long> groupFavorites(long user, long groupId) {
        return users.favorites(user).stream().filter(f -> f.group() == groupId).map(Favorite::id).toList();
    }

    /** Pantalla de un grupo: sus favoritos, el álbum con todas sus cámaras y las opciones del grupo. */
    private void group(Ctx ctx, long id, int page) throws Exception {
        var t = ctx.t;
        var g = users.group(ctx.user, id);
        if (g.isEmpty()) {
            favorites(ctx, 0);
            return;
        }
        var members = users.favorites(ctx.user).stream().filter(f -> f.group() == id).toList();
        var cameras = expand(ctx.user, members.stream().map(Favorite::id).toList());
        var keyboard = new Keyboard();
        if (!cameras.isEmpty()) {
            keyboard.row(t.get("btn.groupAlbum", cameras.size()), "fga:" + id);
        }
        for (Favorite f : page(members, page, 8)) {
            keyboard.row((f.isSegment() ? "🛣️ " : "📷 ") + Views.shorten(f.label(), 40), "fo:" + f.id(),
                    "✏️", "fe:" + f.id()).together();
        }
        pager(ctx, keyboard, "fg:" + id + ":", page, members.size(), 8);
        keyboard.row(t.get("btn.renameGroup"), "fgr:" + id, t.get("btn.ungroup"), "fgd:" + id);
        keyboard.add(back(ctx, "favs:0").rows().getFirst());
        out.text(ctx.target, t.get("groups.title", Views.html(g.get().name()), ctx.v.count(cameras.size(),
                "groups.cameras")), keyboard);
    }

    /**
     * Pide el nombre de un grupo.
     *
     * @param purpose {@code group-new} (grupo nuevo para lo que se está guardando) o {@code group-rename}
     * @param id      grupo que se renombra (0 si es nuevo)
     */
    private void askGroupName(Ctx ctx, String purpose, long id) throws Exception {
        ctx.s.prompt = purpose;
        ctx.s.promptArg = String.valueOf(id);
        String text = purpose.equals("group-new") ? ctx.t.get("groups.namePrompt")
                : ctx.t.get("groups.renamePrompt", users.group(ctx.user, id).map(g -> Views.html(g.name())).orElse(""));
        String back = purpose.equals("group-new") ? (ctx.s.groupFavorite != 0 || !ctx.s.groupCameras.isEmpty() ? "ngc"
                : "favs:0") : "fg:" + id;
        if (purpose.equals("group-new") && ctx.s.groupFavorite != 0) {
            back = "fgm:" + ctx.s.groupFavorite;
        }
        out.text(ctx.target, text, back(ctx, back));
    }

    /** Nombre escrito por el usuario sin caracteres de control ni espacios sobrantes, y con {@code max} caracteres. */
    private static String cleanName(String text, int max) {
        String clean = text.replaceAll("[\\p{Cntrl}]", "").replaceAll("\\s+", " ").strip();
        return clean.isEmpty() ? "" : Views.shorten(clean, max);
    }

    /** Pide confirmación antes de eliminar. */
    private void confirmRemove(Ctx ctx, long id) throws Exception {
        var favorite = users.favorite(ctx.user, id);
        if (favorite.isEmpty()) {
            favorites(ctx, 0);
            return;
        }
        out.text(ctx.target, ctx.t.get("favorites.removeConfirm", Views.html(favorite.get().label())),
                new Keyboard().row(ctx.t.get("btn.confirmRemove"), "fdy:" + id, ctx.t.get("btn.cancel"), "favs:0")
                        .row(ctx.t.get("btn.home"), "menu"));
    }

    // ================================================================ Alertas («Mi trayecto»)

    /** Lista de alertas programadas. */
    private void alerts(Ctx ctx) throws Exception {
        alerts(ctx, "");
    }

    /** Lista de alertas; {@code notice} es una línea de confirmación opcional al principio. */
    private void alerts(Ctx ctx, String notice) throws Exception {
        var t = ctx.t;
        var alarms = users.alarms(ctx.user);
        var favorites = users.favorites(ctx.user).stream().collect(Collectors.toMap(Favorite::id, Favorite::label));
        var lines = new ArrayList<String>();
        if (!notice.isEmpty()) {
            lines.add(notice);
        }
        // La explicación completa solo se muestra mientras no hay alertas.
        lines.add(t.get(alarms.isEmpty() ? "alerts.title" : "alerts.titleShort"));
        if (alarms.isEmpty()) {
            lines.add("");
            lines.add(t.get("alerts.none"));
        }
        var keyboard = new Keyboard();
        for (Alarm alarm : alarms) {
            String names = alarm.favorites().stream().map(favorites::get).filter(java.util.Objects::nonNull)
                    .map(Views::html).collect(Collectors.joining(", "));
            lines.add(t.get("alerts.item", alarm.clock(), ctx.v.days(alarm.days()), names));
            keyboard.row(t.get("btn.deleteAlarm", alarm.clock(), ctx.v.days(alarm.days())), "adel:" + alarm.id());
        }
        keyboard.row(t.get("btn.newAlarm"), "an");
        keyboard.add(back(ctx, "menu").rows().getFirst());
        out.text(ctx.target, String.join("\n", lines), keyboard);
    }

    /** Paso 1 de una alerta nueva: elegir los favoritos (como mucho los 20 primeros). */
    private void alarmFavorites(Ctx ctx) throws Exception {
        alarmFavorites(ctx, 0);
    }

    /** Paso 1 de una alerta nueva, en páginas de 10 favoritos (las marcas se conservan al cambiar de página). */
    private void alarmFavorites(Ctx ctx, int page) throws Exception {
        var t = ctx.t;
        var list = users.favorites(ctx.user);
        if (list.isEmpty()) {
            out.text(ctx.target, t.get("alerts.needFavorites"),
                    new Keyboard().row(t.get("btn.cameras"), "types").add(back(ctx, "alerts").rows().getFirst()));
            return;
        }
        var keyboard = new Keyboard();
        for (Favorite f : page(list, page, 10)) {
            boolean on = ctx.s.alarmFavorites.contains(f.id());
            keyboard.row((on ? ctx.mark(true) : "⬜ ") + Views.shorten(f.label(), 50), "at:" + f.id() + ":" + page);
        }
        pager(ctx, keyboard, "afp:", page, list.size(), 10);
        if (!ctx.s.alarmFavorites.isEmpty()) {
            keyboard.row(t.get("btn.continue"), "ad");
        }
        keyboard.add(back(ctx, "alerts").rows().getFirst());
        out.text(ctx.target, t.get("alerts.step1"), keyboard);
    }

    /** Marca o desmarca un favorito para la alerta en preparación. */
    private void toggleAlarmFavorite(Ctx ctx, long id, int page) throws Exception {
        var selected = new ArrayList<>(ctx.s.alarmFavorites);
        if (!selected.remove(id)) {
            selected.add(id);
        }
        ctx.s.alarmFavorites = List.copyOf(selected);
        alarmFavorites(ctx, page);
    }

    /** Paso 2: elegir los días, con opciones rápidas o días sueltos. */
    private void alarmDays(Ctx ctx) throws Exception {
        var t = ctx.t;
        if (ctx.s.alarmFavorites.isEmpty()) {
            alarmFavorites(ctx);
            return;
        }
        var keyboard = new Keyboard()
                .row(t.get("days.work"), "ady:12345", t.get("days.all"), "ady:1234567")
                .row(t.get("days.weekend"), "ady:67");
        var custom = new ArrayList<Button>();
        for (char day = '1'; day <= '7'; day++) {
            boolean on = ctx.s.alarmDays.indexOf(day) >= 0;
            custom.add(Button.of(ctx.mark(on).strip() + t.get("day.short." + day), "adt:" + day));
        }
        keyboard.add(custom);
        if (!ctx.s.alarmDays.isEmpty()) {
            keyboard.row(t.get("btn.continueDays", ctx.v.days(ctx.s.alarmDays)), "atime");
        }
        keyboard.add(back(ctx, "an").rows().getFirst());
        out.text(ctx.target, t.get("alerts.step2"), keyboard);
    }

    /** Marca o desmarca un día (1 = lunes … 7 = domingo). */
    private void toggleAlarmDay(Ctx ctx, String day) throws Exception {
        var days = new TreeSet<Character>();
        ctx.s.alarmDays.chars().forEach(c -> days.add((char) c));
        char d = day.charAt(0);
        if (!days.remove(d)) {
            days.add(d);
        }
        ctx.s.alarmDays = days.stream().map(String::valueOf).collect(Collectors.joining());
        alarmDays(ctx);
    }

    /** Horas frecuentes para elegir con un toque. */
    private Keyboard alarmTimeKeyboard(Ctx ctx) {
        var buttons = new ArrayList<Button>();
        for (String time : List.of("06:30", "07:00", "07:30", "08:00", "08:30", "09:00", "14:00", "18:00")) {
            buttons.add(Button.of(time, "atm:" + time));
        }
        return new Keyboard().grid(buttons, 4).add(back(ctx, "ad").rows().getFirst());
    }

    /** Paso 3: elegir la hora con un botón o escribirla. */
    private void alarmTime(Ctx ctx) throws Exception {
        if (ctx.s.alarmFavorites.isEmpty() || ctx.s.alarmDays.isEmpty()) {
            alarmDays(ctx);
            return;
        }
        ctx.s.prompt = "alarm-time";
        out.text(ctx.target, ctx.t.get("alerts.step3", ctx.v.days(ctx.s.alarmDays)), alarmTimeKeyboard(ctx));
    }

    /**
     * Crea la alerta en preparación a la hora indicada.
     *
     * @param text hora en formato de 24 horas ({@code 7:40}, {@code 07.40}, {@code 7h40})
     * @return {@code false} si la hora no es válida o falta algún paso
     */
    private boolean createAlarm(Ctx ctx, String text) throws Exception {
        var m = CLOCK.matcher(text);
        if (!m.matches() || ctx.s.alarmFavorites.isEmpty() || ctx.s.alarmDays.isEmpty()) {
            return false;
        }
        LocalTime time;
        try {
            time = LocalTime.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
        } catch (RuntimeException e) {
            return false;
        }
        String clockText = time.format(DateTimeFormatter.ofPattern("HH:mm"));
        users.addAlarm(ctx.user, clockText, ctx.s.alarmDays, ctx.s.alarmFavorites);
        ctx.toast = ctx.t.get("toast.alarmCreated");
        String days = ctx.v.days(ctx.s.alarmDays);
        ctx.s.alarmFavorites = List.of();
        ctx.s.alarmDays = "";
        ctx.s.prompt = "";
        alerts(ctx, ctx.t.get("alerts.created", clockText, days));
        return true;
    }

    /** Entrega una alerta programada: resumen de incidencias de los favoritos y álbum de cámaras. */
    public void deliverAlarm(Alarm alarm) throws Exception {
        deliverAlarm(alarm, false, () -> { });
    }

    /**
     * Entrega una alerta programada en dos partes, resumen y álbum, para poder reintentar solo la que falle.
     *
     * @param summarySent el resumen ya se envió en un intento anterior: solo se envía el álbum
     * @param onSummary   se ejecuta en cuanto Telegram acepta el resumen (para registrarlo)
     */
    public void deliverAlarm(Alarm alarm, boolean summarySent, Runnable onSummary) throws Exception {
        Preferences prefs = users.preferences(alarm.user());
        var ctx = new Ctx(alarm.user(), Target.fresh(alarm.user(), prefs.plainText()), prefs, null);
        var favorites = users.favorites(alarm.user()).stream().filter(f -> alarm.favorites().contains(f.id())).toList();
        var affecting = feeds.incidents().stream()
                .filter(i -> favorites.stream().anyMatch(f -> affects(f, i))).sorted(byImpact()).toList();
        var lines = new ArrayList<String>();
        lines.add(ctx.t.get("alerts.delivery", alarm.clock()));
        lines.add(ctx.v.levelLine(affecting, feeds.updated(TrafficSource.INCIDENTS), "scope.trip"));
        affecting.stream().limit(5).forEach(i -> lines.add(ctx.v.incidentShort(i)));
        if (ctx.needsConsent()) {
            // En movimiento: se envía el resumen y las imágenes quedan a la espera de confirmar el modo acompañante.
            ctx.s.pending = "alalb:" + alarm.id();
            ctx.s.albumBack = "alerts";
            lines.add("");
            lines.add(ctx.t.get("passenger.ask"));
            out.text(ctx.target, String.join("\n", lines), new Keyboard()
                    .row(ctx.t.get("btn.passenger"), "pax")
                    .row(ctx.t.get("btn.alerts"), "alerts", ctx.t.get("btn.home"), "menu"));
            onSummary.run();
            return;
        }
        if (!summarySent) {
            out.text(ctx.target, String.join("\n", lines), null);
            onSummary.run();
        }
        ctx.s.albumBack = "alerts";
        album(ctx, expand(alarm.user(), alarm.favorites()), "alalb:" + alarm.id());
    }

    /**
     * Indica si una incidencia afecta a un favorito: dentro del tramo o, si es una cámara, a menos de 5 km de su PK.
     */
    static boolean affects(Favorite f, Incident i) {
        return i.affects(f.road(), f.lo(), f.hi(), f.isSegment() ? 0 : FAVORITE_MARGIN_KM);
    }

    /** Envía un aviso de incidencias graves en los favoritos del usuario. */
    public void deliverWarning(long user, List<Incident> incidents) throws Exception {
        deliverWarning(user, incidents, Set.of(), 0);
    }

    /**
     * Envía un aviso de incidencias graves en los favoritos del usuario.
     *
     * @param incidents incidencias que se muestran con su ficha
     * @param escalated identificadores de las que ya se habían avisado y han empeorado (se señalan)
     * @param more      incidencias nuevas que no caben en el mensaje y se resumen como «… y N más»
     */
    public void deliverWarning(long user, List<Incident> incidents, Set<String> escalated, int more) throws Exception {
        Preferences prefs = users.preferences(user);
        var ctx = new Ctx(user, Target.fresh(user, prefs.plainText()), prefs, null);
        var lines = new ArrayList<String>();
        lines.add(ctx.t.get("warning.title") + " · "
                + ctx.t.get("data.updated", ctx.v.age(feeds.updated(TrafficSource.INCIDENTS))));
        incidents.forEach(i -> {
            lines.add("");
            if (escalated.contains(i.id())) {
                lines.add(ctx.t.get("warning.escalated"));
            }
            lines.add(ctx.v.incidentCard(i, null));
        });
        var keyboard = new Keyboard();
        if (more > 0) {
            lines.add("");
            lines.add(ctx.t.get("warning.more", more));
            keyboard.row(ctx.t.get("btn.favoriteIncidents"), "if:0");
        }
        out.text(ctx.target, String.join("\n", lines), keyboard
                .row(ctx.t.get("btn.favorites"), "favs:0", ctx.t.get("btn.disableWarnings"), "warnoff")
                .row(ctx.t.get("btn.home"), "menu"));
    }

    // ================================================================ Ruta

    /** Inicia una ruta pidiendo el origen. */
    private void routeStart(Ctx ctx) throws Exception {
        if (!catalogReady(ctx)) {
            return;
        }
        ctx.s.routeOrigin = null;
        askLocation(ctx, "route-origin");
        ctx.s.prompt = "route-origin";
    }

    /** Resultado de una ruta: incidencias y una muestra de cámaras repartida a lo largo del recorrido. */
    private void route(Ctx ctx, Corridor corridor) throws Exception {
        var t = ctx.t;
        ctx.s.routeOrigin = null;
        ctx.s.lastRoute = corridor;
        var cameras = corridor.filter(feeds.cameras().all());
        var incidents = corridor.incidents(feeds.incidents()); // También los tramos que cruzan el recorrido.
        albumAction(ctx, cameras, 0); // Lista del botón de álbum (con su versión).
        ctx.s.albumBack = "rres";
        var lines = new ArrayList<String>();
        lines.add(t.get("route.result", t.number(corridor.lengthKm()), cameras.size()));
        lines.add(ctx.v.levelLine(incidents, feeds.updated(TrafficSource.INCIDENTS), "scope.route"));
        incidents.stream().sorted(byImpact()).limit(6).forEach(i -> lines.add(ctx.v.incidentShort(i)));
        if (incidents.size() > 6) {
            lines.add(t.get("caption.more", incidents.size() - 6));
        }
        lines.add("");
        lines.add(t.get("route.note"));
        var keyboard = new Keyboard().grid(sample(cameras, 8).stream()
                .map(c -> Button.of(ctx.v.cameraButton(c), "cam:" + c.id())).toList(), 2);
        if (!cameras.isEmpty()) {
            keyboard.row(t.get("btn.album", Math.min(10, cameras.size())), albumAction(ctx, cameras, 0));
        }
        keyboard.row(t.get("btn.newRoute"), "route", t.get("btn.home"), "menu");
        out.text(ctx.target, String.join("\n", lines), keyboard);
    }

    /** Hasta {@code n} elementos repartidos uniformemente a lo largo de la lista. */
    static <T> List<T> sample(List<T> list, int n) {
        if (list.size() <= n) {
            return list;
        }
        var picked = new LinkedHashSet<T>();
        for (int i = 0; i < n; i++) {
            picked.add(list.get((int) Math.round(i * (list.size() - 1) / (double) (n - 1))));
        }
        return List.copyOf(picked);
    }

    // ================================================================ Ajustes

    /**
     * Pantalla de ajustes: cada botón muestra el valor actual y abre una pantalla con la explicación y las opciones
     * (radio, cámaras, sentido) o cambia el ajuste directamente (avisos, idioma, lectura simplificada). Ningún botón
     * es un simple título, para que todo lo que parece pulsable haga algo.
     */
    private void settings(Ctx ctx) throws Exception {
        var t = ctx.t;
        var p = ctx.prefs;
        String text = t.get("settings.title") + "\n" + t.get("settings.hint")
                + (ctx.passenger() ? "\n" + t.get("settings.passenger") : "");
        var keyboard = new Keyboard()
                .row(t.get("settings.radius", p.radiusKm()), "setr")
                .row(t.get("settings.count", p.cameraCount()), "setc")
                .row(t.get("settings.direction", ctx.v.directionName(p.direction())), "setd")
                .row(t.get(p.warnings() ? "btn.warningsOn" : "btn.warningsOff"), p.warnings() ? "warnoff" : "warnon")
                .row(t.get(p.plainText() ? "btn.plainOn" : "btn.plainOff"), "plain")
                .row(t.get("btn.otherLanguage"), "lang:" + (t.language().equals("en") ? "es" : "en"));
        keyboard.add(back(ctx, "menu").rows().getFirst());
        out.text(ctx.target, text, keyboard);
    }

    /** Pantalla de un ajuste con varias opciones: explicación y una fila de botones con la opción actual marcada. */
    private void settingOptions(Ctx ctx, String kind) throws Exception {
        var t = ctx.t;
        var p = ctx.prefs;
        Function<Boolean, String> mark = ctx::mark;
        var keyboard = new Keyboard();
        String text;
        switch (kind) {
            case "r" -> {
                text = t.get("settings.radiusHelp");
                keyboard.add(RADII.stream()
                        .map(r -> Button.of(mark.apply(r == p.radiusKm()) + r + " km", "rad:" + r)).toList());
            }
            case "c" -> {
                text = t.get("settings.countHelp");
                keyboard.add(COUNTS.stream()
                        .map(c -> Button.of(mark.apply(c == p.cameraCount()) + c, "cnt:" + c)).toList());
            }
            default -> {
                text = t.get("settings.directionHelp");
                List.of(Direction.UP, Direction.DOWN, Direction.BOTH).forEach(d -> keyboard.row(
                        mark.apply(d == p.direction()) + ctx.v.direction(d), "pdir:" + d.name()));
            }
        }
        keyboard.add(back(ctx, "set").rows().getFirst());
        out.text(ctx.target, text, keyboard);
    }

    /** Guarda un ajuste y vuelve a la pantalla de ajustes con una confirmación. */
    private void updateSetting(Ctx ctx, Setting setting, Object value) throws Exception {
        users.update(ctx.user, setting, value);
        ctx.toast = ctx.t.get("toast.settingSaved");
        settings(new Ctx(ctx.user, ctx.target, users.preferences(ctx.user), null));
    }

    /**
     * Activa o desactiva los avisos (sin efecto si ya estaban así). Al activarlos, las incidencias ya vigentes se dan por
     * avisadas: solo se notifican las nuevas.
     */
    private void setWarnings(Ctx ctx, boolean enable) throws Exception {
        // Acción idempotente: pulsar dos veces «Desactivar avisos» (o un botón de un mensaje antiguo) siempre los deja
        // desactivados; nunca los vuelve a activar.
        if (enable && !ctx.prefs.warnings()) {
            // Las incidencias ya activas no se notifican: solo las que aparezcan a partir de ahora.
            var favorites = users.favorites(ctx.user);
            feeds.incidents().stream().filter(i -> favorites.stream().anyMatch(f -> affects(f, i)))
                    .forEach(i -> users.markSent(ctx.user, AlertScheduler.warningKey(i)));
        }
        users.update(ctx.user, Setting.WARNINGS, enable);
        ctx.toast = ctx.t.get(enable ? "toast.warningsOn" : "toast.warningsOff");
        if (ctx.target.messageId() != 0 && !ctx.target.photo()) {
            settings(new Ctx(ctx.user, ctx.target, users.preferences(ctx.user), null));
        }
    }

    // ================================================================ Modo inline

    /**
     * Modo inline ({@code @vistavialbot A-6 km 20} en cualquier chat): devuelve hasta 10 cámaras para compartir. Si el
     * usuario no aceptó el aviso de uso o debe confirmar el modo acompañante, se le invita a abrir el bot.
     */
    private void inline(JsonNode q) throws Exception {
        long user = q.at("/from/id").asLong();
        Preferences prefs = users.preferences(user);
        var t = Texts.of(prefs.language());
        var views = new Views(t, clock.get(), prefs.plainText());
        var results = new ArrayList<Map<String, Object>>();
        var query = RoadQuery.parse(q.path("query").asText(""));
        long now = clock.get().getEpochSecond();
        boolean consent = motion.needsConsent(user, now);
        boolean allowed = prefs.accepted() && !consent && !throttled(user);
        if (allowed && query.isPresent()) {
            var rq = query.get();
            // Mismo criterio que en el chat: sentido pedido o, si no se indica, el preferido (y ambos si no hay).
            Direction d = rq.direction() != null ? rq.direction() : prefs.direction();
            var found = feeds.cameras().closestByPk(rq.road(), rq.pk(), d);
            if (found.isEmpty() && d != Direction.BOTH) {
                found = feeds.cameras().closestByPk(rq.road(), rq.pk(), Direction.BOTH);
            }
            for (Camera c : found.stream().limit(10).toList()) {
                var near = feeds.incidentsAround(c, CAMERA_INCIDENT_RADIUS_KM);
                results.add(Map.of("type", "photo", "id", c.id(), "photo_url", c.imageUrl(),
                        "thumbnail_url", c.imageUrl(), "title", views.cameraButton(c),
                        "caption", views.caption(c, null, near, feeds.updated(TrafficSource.INCIDENTS),
                                motion.isPassenger(user, now)),
                        "parse_mode", "HTML"));
            }
        }
        var answer = new LinkedHashMap<String, Object>();
        answer.put("inline_query_id", q.path("id").asText());
        answer.put("results", results);
        // Los resultados dependen de si el usuario se desplaza: con una ubicación en directo activa no se guardan.
        boolean live = motion.isMoving(user, now) || motion.isPassenger(user, now);
        answer.put("cache_time", live ? 0 : 30);
        answer.put("is_personal", true);
        if (!allowed || results.isEmpty()) {
            String hint = !prefs.accepted() ? "inline.start" : consent ? "inline.passenger" : "inline.hint";
            answer.put("button", Map.of("text", t.get(hint), "start_parameter", "inline"));
        }
        out.api().call("answerInlineQuery", answer);
    }

    @Override
    public void close() {
        janitor.shutdownNow();
        // Se terminan las acciones ya recibidas (por ejemplo, guardar un favorito) antes de cerrar la base de datos,
        // con un plazo para no bloquear el apagado.
        for (ExecutorService lane : lanes) {
            lane.shutdown();
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        try {
            for (ExecutorService lane : lanes) {
                lane.awaitTermination(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        for (ExecutorService lane : lanes) {
            lane.shutdownNow();
        }
    }
}
