/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.bootstrap;

import com.fasterxml.jackson.databind.JsonNode;
import es.vistavial.adapters.cache.ImageCache;
import es.vistavial.adapters.dgt.HttpFetcher;
import es.vistavial.adapters.dgt.TrafficFeeds;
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
import java.util.Map;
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
    /** Formato de un token de la Bot API. */
    private static final String TOKEN_PATTERN = "\\d{5,}:[A-Za-z0-9_-]{30,}";

    /** Clase de arranque: no se instancia. */
    private Main() {
    }

    /**
     * Arranca el bot y traduce los errores conocidos en mensajes claros y códigos de salida: 1 para errores de Telegram
     * o inesperados, 2 para errores de configuración.
     *
     * @param args no se usan: la configuración se lee de {@code config/application.properties} y del entorno
     */
    public static void main(String[] args) {
        try {
            run();
        } catch (TelegramException e) {
            log.error(switch (e.code()) {
                case 401, 404 -> "Telegram ha rechazado el token. Revisa TELEGRAM_BOT_TOKEN.";
                case 409 -> "Ya hay otra instancia del bot recibiendo mensajes (o un webhook activo). Ciérrala y vuelve a intentarlo.";
                default -> "Error de Telegram: " + e.getMessage();
            });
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
     * En Windows, el cliente HTTP del JDK crea un socket local (AF_UNIX) en la carpeta temporal del usuario. Algunos
     * antivirus o políticas de seguridad lo impiden y la conexión falla con «Unable to establish loopback connection».
     * Para evitarlo se usa una carpeta propia ({@code data/tmp} o, si la ruta es demasiado larga,
     * {@code %LOCALAPPDATA%\VistaVial\tmp}) salvo que se indique otra con {@code -Djdk.net.unixdomain.tmpdir}. Debe
     * ejecutarse antes de abrir cualquier conexión.
     */
    private static void prepareSocketDirectory() {
        if (System.getProperty("jdk.net.unixdomain.tmpdir") != null) {
            return;
        }
        // La ruta de un socket local admite poco más de 100 caracteres: si el bot está en una carpeta muy profunda se usa
        // una carpeta corta del perfil del usuario.
        var candidates = new java.util.ArrayList<Path>();
        try {
            candidates.add(installDir().resolve("data").resolve("tmp"));
        } catch (Exception ignored) {
            // Ubicación del JAR desconocida: se prueban las demás.
        }
        String local = System.getenv("LOCALAPPDATA");
        if (local != null && !local.isBlank()) {
            candidates.add(Path.of(local, "VistaVial", "tmp"));
        }
        for (Path dir : candidates) {
            if (dir.toString().length() < 90) {
                try {
                    Files.createDirectories(dir);
                    System.setProperty("jdk.net.unixdomain.tmpdir", dir.toString());
                    return;
                } catch (Exception ignored) {
                    // Sin permiso de escritura: se prueba la siguiente.
                }
            }
        }
        // Si ninguna sirve, se usa la carpeta temporal por defecto.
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
     * Conecta todos los componentes y bloquea el hilo recibiendo actualizaciones hasta que se detiene el bot (Ctrl+C o
     * cierre de la ventana).
     *
     * @throws Exception si falla la configuración, la conexión con Telegram o la base de datos
     */
    static void run() throws Exception {
        String version = Main.class.getPackage().getImplementationVersion();
        log.info("Vista Vial {} · Java {}", version == null ? "dev" : version, Runtime.version());

        Config config = Config.load(System.getenv(), installDir(), Path.of("").toAbsolutePath());
        log.info("Configuración: {}", config.file() == null ? "solo variables de entorno" : config.file());
        String token = config.token();
        if (!token.matches(TOKEN_PATTERN)) {
            throw new IllegalArgumentException(
                    "falta TELEGRAM_BOT_TOKEN (defínelo en config/application.properties o como variable de entorno)");
        }

        var api = new TelegramClient(token);
        JsonNode me = connect(api);
        String username = me.path("username").asText();
        log.info("Conectado a Telegram como @{}", username);
        if (!api.call("getWebhookInfo", Map.of()).path("url").asText("").isBlank()) {
            // Un webhook activo indica que otro despliegue usa este bot: no se le quita sin permiso explícito.
            if (!Boolean.parseBoolean(config.string("telegram.replace.webhook", "false"))) {
                throw new IllegalArgumentException("el bot tiene un webhook configurado, probablemente de otro "
                        + "despliegue. Para usar este equipo en su lugar, añade telegram.replace.webhook=true a "
                        + "config/application.properties");
            }
            log.warn("Había un webhook configurado; se elimina para usar long polling (telegram.replace.webhook).");
            api.call("deleteWebhook", Map.of("drop_pending_updates", false));
        }

        var http = new HttpFetcher();
        var stopped = new CountDownLatch(1);
        try (var users = new SqliteUserRepository(config.path("db.path", "data/vistavial.db"),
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
