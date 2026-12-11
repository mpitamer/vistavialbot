/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.bootstrap;

import com.fasterxml.jackson.databind.JsonNode;
import es.vistavial.adapters.cache.ImageCache;
import es.vistavial.adapters.dgt.HttpFetcher;
import es.vistavial.adapters.dgt.TrafficFeeds;
import es.vistavial.adapters.persistence.AccessLists;
import es.vistavial.adapters.persistence.ActivityFile;
import es.vistavial.adapters.persistence.DatabaseBackups;
import es.vistavial.adapters.persistence.SqliteUserRepository;
import es.vistavial.adapters.telegram.AlertScheduler;
import es.vistavial.adapters.telegram.BotController;
import es.vistavial.adapters.telegram.LongPollingSource;
import es.vistavial.adapters.telegram.Messenger;
import es.vistavial.adapters.telegram.TelegramClient;
import es.vistavial.adapters.telegram.TelegramClient.TelegramException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Punto de entrada: carga la configuración, conecta los componentes y arranca el long polling. */
public final class Main {

    static {
        prepareSocketDirectory();
    }

    /** Registro de la clase. */
    private static final Logger log = LoggerFactory.getLogger(Main.class);
    /** Propiedad del JDK con la carpeta de los sockets locales. */
    private static final String SOCKET_DIRECTORY = "jdk.net.unixdomain.tmpdir";
    /** Formato de un token de la Bot API. */
    private static final String TOKEN_PATTERN = "\\d{5,}:[A-Za-z0-9_-]{30,}";

    /** Clase de arranque: no se instancia. */
    private Main() {
    }

    /**
     * Arranca el bot y traduce los errores conocidos en mensajes claros y códigos de salida: 1 para errores
     * de Telegram o inesperados, 2 para errores de configuración.
     *
     * @param args no se usan: la configuración se lee de {@code config/application.properties} y del entorno
     */
    public static void main(String[] args) {
        try {
            run();
        } catch (TelegramException e) {
            log.error(telegramError(e));
            System.exit(1);
        } catch (IllegalArgumentException e) {
            log.error("Configuración no válida: {}", e.getMessage());
            System.exit(2);
        } catch (Exception e) {
            // Con la traza: puede ocurrir al arrancar o tras horas en marcha, y sin ella no se sabe dónde.
            log.error("Vista Vial se ha detenido por un error inesperado", e);
            System.exit(1);
        }
    }

    /**
     * En Windows, el cliente HTTP del JDK crea un socket local (AF_UNIX) en la carpeta temporal del usuario.
     * Algunos antivirus o políticas de seguridad lo impiden y la conexión falla con «Unable to establish
     * loopback connection».
     * Para evitarlo se usa una carpeta propia ({@code data/tmp} o, si la ruta es demasiado larga,
     * {@code %USERPROFILE%\.vistavial\tmp} o {@code %LOCALAPPDATA%\VistaVial\tmp}) salvo que se indique otra
     * con {@code -Djdk.net.unixdomain.tmpdir}.
     * No se puede probar antes cuál funciona: Java lee esta carpeta una sola vez, al crear el primer socket.
     * Debe ejecutarse antes de abrir cualquier conexión.
     */
    private static void prepareSocketDirectory() {
        if (System.getProperty(SOCKET_DIRECTORY) == null) {
            // Si ninguna candidata sirve, se usa la carpeta temporal por defecto.
            socketDirectory(socketCandidates(installDirOrNull(), System.getenv("USERPROFILE"),
                    System.getenv("LOCALAPPDATA")))
                    .ifPresent(dir -> System.setProperty(SOCKET_DIRECTORY, dir.toString()));
        }
    }

    /**
     * Carpetas candidatas para el socket local, por orden: {@code data/tmp} del programa,
     * {@code %USERPROFILE%\.vistavial\tmp} y {@code %LOCALAPPDATA%\VistaVial\tmp}, estas dos si se conocen.
     * La carpeta personal va antes que {@code AppData}: hay antivirus que bloquean ahí los sockets locales, como
     * en la carpeta temporal.
     *
     * @param install carpeta de instalación, o {@code null} si no se conoce
     * @param userProfile valor de {@code USERPROFILE}, o {@code null}
     * @param localAppData valor de {@code LOCALAPPDATA}, o {@code null}
     * @return las candidatas
     */
    static List<Path> socketCandidates(Path install, String userProfile, String localAppData) {
        var candidates = new ArrayList<Path>();
        if (install != null) {
            candidates.add(install.resolve("data").resolve("tmp"));
        }
        if (userProfile != null && !userProfile.isBlank()) {
            candidates.add(Path.of(userProfile, ".vistavial", "tmp"));
        }
        if (localAppData != null && !localAppData.isBlank()) {
            candidates.add(Path.of(localAppData, "VistaVial", "tmp"));
        }
        return candidates;
    }

    /**
     * Primera candidata de ruta corta que se puede crear (la crea si no existe).
     * La ruta de un socket local admite poco más de 100 caracteres, y el nombre del socket ocupa el resto.
     *
     * @param candidates carpetas, por orden de preferencia
     * @return la carpeta, o vacío si ninguna sirve
     */
    static Optional<Path> socketDirectory(List<Path> candidates) {
        for (Path dir : candidates) {
            if (dir.toString().length() < 90) {
                try {
                    return Optional.of(Files.createDirectories(dir));
                } catch (Exception ignored) {
                    // Sin permiso de escritura: se prueba la siguiente.
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Carpeta de instalación, sin error si no se puede saber.
     *
     * @return la carpeta, o {@code null} si se desconoce la ubicación del JAR
     */
    private static Path installDirOrNull() {
        try {
            return installDir();
        } catch (Exception ignored) {
            return null; // Ubicación del JAR desconocida: se prueban las demás candidatas.
        }
    }

    /**
     * Directorio del JAR (o el directorio raíz del proyecto si se ejecuta desde {@code target/}).
     *
     * @return la carpeta de instalación
     * @throws Exception si no se puede determinar la ubicación del JAR
     */
    static Path installDir() throws Exception {
        Path location = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toAbsolutePath();
        Path dir = Files.isDirectory(location) ? location : location.getParent();
        while (dir != null && (dir.endsWith("target") || dir.endsWith("classes"))) {
            dir = dir.getParent();
        }
        return dir == null ? Path.of("").toAbsolutePath() : dir;
    }

    /**
     * Conecta todos los componentes y bloquea el hilo recibiendo actualizaciones hasta que se detiene el bot
     * (Ctrl+C o cierre de la ventana).
     *
     * @throws Exception si falla la configuración, la conexión con Telegram o la base de datos
     */
    static void run() throws Exception {
        log.info("Vista Vial {} · Java {}", version(), Runtime.version());

        Config config = Config.load(System.getenv(), installDir(), Path.of("").toAbsolutePath());
        log.info("Configuración: {}", Optional.ofNullable(config.file()).map(Path::toString)
                .orElse("solo variables de entorno"));
        String token = config.token();
        requireToken(token);

        var api = new TelegramClient(token);
        JsonNode me = connect(api);
        String username = me.path("username").asText();
        log.info("Conectado a Telegram como @{}", username);
        if (replaceWebhook(api.call("getWebhookInfo", Map.of()).path("url").asText(""),
                Boolean.parseBoolean(config.string("telegram.replace.webhook", "false")))) {
            log.warn("Había un webhook configurado; se elimina para usar long polling (telegram.replace.webhook).");
            api.call("deleteWebhook", Map.of("drop_pending_updates", false));
        }

        var http = new HttpFetcher();
        var stopped = new CountDownLatch(1);
        Path database = config.path("db.path", "data/vistavial.db");
        try (var users = new SqliteUserRepository(database,
                        config.integer("search.radius.km", 25, 1, 200), config.integer("search.count", 5, 1, 10),
                        config.string("language", "es"));
                var feeds = new TrafficFeeds(http, config.properties());
                var bot = new BotController(new Messenger(api), feeds, users,
                        new ImageCache(http, config.integer("images.ttl.seconds", ImageCache.DEFAULT_FRESH_SECONDS, 1, 600)), config.admins(),
                        Instant::now);
                var alerts = new AlertScheduler(users, feeds, bot, Instant::now);
                var backups = new DatabaseBackups(users, config.path("backup.dir", "data/backups"),
                        config.integer("backup.keep", 14, 0, 365), Instant::now);
                var polling = new LongPollingSource(api)) {
            bot.setBotUsername(username);
            // Junto a la base de datos, fuera del repositorio (data/ está en .gitignore).
            bot.setActivityLog(new ActivityFile(database.resolveSibling("consultas.txt"), ZoneId.systemDefault()));
            bot.setAccessPolicy(new AccessLists(database.resolveSibling("blacklist.txt"),
                    database.resolveSibling("whitelist.txt")));
            Runtime.getRuntime().addShutdownHook(Thread.ofPlatform().unstarted(() -> {
                log.info("Deteniendo Vista Vial…");
                polling.stop();
                try {
                    stopped.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }));
            bot.register();
            feeds.start();
            alerts.start();
            backups.start();
            log.info("Bot en marcha. Abre https://t.me/{} y envía /start. Pulsa Ctrl+C para detenerlo.", username);
            polling.run(bot::enqueue);
        } finally {
            stopped.countDown();
        }
    }

    /**
     * Versión del programa, del manifiesto del JAR.
     *
     * @return la versión, o {@code dev} si se ejecuta sin empaquetar
     */
    private static String version() {
        return Optional.ofNullable(Main.class.getPackage().getImplementationVersion()).orElse("dev");
    }

    /**
     * Mensaje para un error de Telegram al arrancar, con lo que hay que hacer en los casos habituales.
     *
     * @param e error de Telegram
     * @return el mensaje
     */
    static String telegramError(TelegramException e) {
        return switch (e.code()) {
            case 401, 404 -> "Telegram ha rechazado el token. Revisa TELEGRAM_BOT_TOKEN.";
            case 409 -> "Ya hay otra instancia del bot recibiendo mensajes (o un webhook activo). Ciérrala y vuelve a "
                    + "intentarlo.";
            default -> "Error de Telegram: " + e.getMessage();
        };
    }

    /**
     * Comprueba que el token tiene el formato de la Bot API.
     *
     * @param token token de la configuración, quizá vacío
     * @throws IllegalArgumentException si falta o no tiene ese formato
     */
    static void requireToken(String token) {
        if (!token.matches(TOKEN_PATTERN)) {
            throw new IllegalArgumentException(
                    "falta TELEGRAM_BOT_TOKEN (defínelo en config/application.properties o como variable de entorno)");
        }
    }

    /**
     * Decide qué hacer con el webhook del bot.
     * Un webhook activo indica que otro despliegue usa este bot: no se le quita sin permiso explícito.
     *
     * @param webhookUrl dirección del webhook configurado, o vacía si no hay
     * @param allowed la configuración permite quitarlo ({@code telegram.replace.webhook})
     * @return {@code true} si hay que quitarlo para usar long polling
     * @throws IllegalArgumentException si hay uno y no se permite quitarlo
     */
    static boolean replaceWebhook(String webhookUrl, boolean allowed) {
        if (webhookUrl.isBlank()) {
            return false;
        }
        if (!allowed) {
            throw new IllegalArgumentException("el bot tiene un webhook configurado, probablemente de otro "
                    + "despliegue. Para usar este equipo en su lugar, añade telegram.replace.webhook=true a "
                    + "config/application.properties");
        }
        return true;
    }

    /**
     * Valida el token con {@code getMe}, reintentando si aún no hay conexión a Internet.
     *
     * @param api cliente de Telegram
     * @return la descripción del bot que devuelve {@code getMe}
     * @throws Exception si Telegram rechaza el token o no hay conexión tras varios intentos
     */
    private static JsonNode connect(TelegramClient api) throws Exception {
        int delay = 2;
        for (int attempt = 1; ; attempt++) {
            try {
                return api.call("getMe", Map.of());
            } catch (TelegramException e) {
                throw e;
            } catch (Exception e) {
                if (attempt >= 6) {
                    throw e;
                }
                log.warn("Sin conexión con Telegram ({}). Reintento {} de 5 en {} s.", e.getClass().getSimpleName(),
                        attempt, delay);
                Thread.sleep(delay * 1000L);
                delay = Math.min(30, delay * 2);
            }
        }
    }
}
