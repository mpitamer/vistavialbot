/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.persistence;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.sqlite.SQLiteConfig;

/**
 * Copias de seguridad automáticas de la base de datos de usuarios: una al día, con el nombre
 * {@code vistavial-AAAA-MM-DD.db}, sin detener el bot. Se conservan las {@code keep} más recientes y se borran las
 * anteriores.
 *
 * <p>Se comprueba cada hora (y un minuto después de arrancar) si falta la copia del día, de modo que un equipo que se
 * apaga por la noche también la hace al encenderse. Cada copia se escribe primero con la extensión {@code .tmp} y se
 * renombra al terminar: una copia interrumpida nunca pasa por buena. Además, cada copia se
 * {@linkplain #valid(Path) comprueba} (que sea una base SQLite íntegra con las tablas del bot) antes de darla por buena,
 * y las antiguas solo se borran cuando la del día es válida: un fichero vacío o dañado con el nombre de hoy se aparta
 * (con la extensión {@code .invalid}) y se rehace, sin que desplace a las copias buenas. Para restaurar una, se detiene el bot y se copia
 * sobre {@code data/vistavial.db} (borrando, si existen, {@code vistavial.db-wal} y {@code vistavial.db-shm}).
 */
public final class DatabaseBackups implements AutoCloseable {

    /** Registro de la clase. */
    private static final Logger log = LoggerFactory.getLogger(DatabaseBackups.class);
    /** Nombre de las copias que gestiona esta clase; cualquier otro fichero de la carpeta se deja intacto. */
    private static final Pattern NAME = Pattern.compile("vistavial-\\d{4}-\\d{2}-\\d{2}\\.db");
    /** Zona horaria con la que se decide el día de cada copia. */
    private static final ZoneId ZONE = ZoneId.of("Europe/Madrid");
    /** Cabecera de todo fichero SQLite. */
    private static final byte[] SQLITE_HEADER = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
    /** Tablas que debe tener una copia de la base de datos del bot. */
    private static final Set<String> TABLES = Set.of("users", "favorites", "alarms", "sent", "state");

    /** Base de datos que se copia. */
    private final SqliteUserRepository users;
    /** Carpeta de las copias. */
    private final Path dir;
    /** Número de copias diarias que se conservan. */
    private final int keep;
    /** Reloj con el que se decide el día de cada copia. */
    private final Supplier<Instant> clock;
    /** Temporizador de la comprobación horaria. */
    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("backups").factory());
    /** Última copia que se comprobó válida, para no repetir la comprobación cada hora. */
    private Path checked;

    /**
     * Prepara las copias; no hace ninguna hasta llamar a {@link #start()}.
     *
     * @param users base de datos que se copia
     * @param dir   carpeta de las copias (se crea si no existe)
     * @param keep  número de copias diarias que se conservan; con 0 no se hace ninguna
     * @param clock reloj
     */
    public DatabaseBackups(SqliteUserRepository users, Path dir, int keep, Supplier<Instant> clock) {
        this.users = users;
        this.dir = dir;
        this.keep = keep;
        this.clock = clock;
    }

    /** Programa la comprobación horaria (la primera, un minuto después de arrancar). */
    public void start() {
        if (keep <= 0) {
            log.info("Copias de seguridad automáticas desactivadas (backup.keep=0).");
            return;
        }
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                backupIfDue();
            } catch (Exception e) {
                log.warn("No se pudo hacer la copia de seguridad de la base de datos en {} ({}: {}). Se reintentará "
                        + "dentro de una hora.", dir, e.getClass().getSimpleName(), e.getMessage());
            }
        }, 1, 60, TimeUnit.MINUTES);
    }

    /**
     * Hace la copia del día si aún no existe (o si la que hay no es válida) y, con una copia del día válida, borra las
     * que sobran.
     *
     * @return la copia creada, o {@code null} si la del día ya existía y es válida
     * @throws Exception si no se puede crear la carpeta o escribir la copia, o si la copia nueva no es válida (entonces
     *                   no se borra ninguna de las anteriores)
     */
    synchronized Path backupIfDue() throws Exception {
        Files.createDirectories(dir);
        Path target = dir.resolve("vistavial-" + LocalDate.ofInstant(clock.get(), ZONE) + ".db");
        Path created = null;
        if (Files.exists(target) && !target.equals(checked) && !valid(target)) {
            Path aside = dir.resolve(target.getFileName() + ".invalid");
            Files.move(target, aside, StandardCopyOption.REPLACE_EXISTING);
            log.warn("La copia de seguridad de hoy no es válida (vacía, dañada o de otra base de datos): se aparta como "
                    + "{} y se rehace.", aside.getFileName());
        }
        if (!Files.exists(target)) {
            Path partial = dir.resolve(target.getFileName() + ".tmp");
            Files.deleteIfExists(partial);
            users.backup(partial);
            if (!valid(partial)) {
                Files.deleteIfExists(partial);
                throw new IOException("la copia recién hecha no es válida; se conservan las anteriores");
            }
            Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE);
            created = target;
            log.info("Copia de seguridad de la base de datos: {} ({} KB)", target, Files.size(target) / 1024);
        }
        checked = target;
        prune();
        return created;
    }

    /**
     * Indica si un fichero es una copia utilizable de la base de datos del bot: una base SQLite que se puede abrir, que
     * supera {@code PRAGMA quick_check} y que tiene las tablas del bot.
     *
     * @param copy fichero que se comprueba
     * @return {@code true} si es una copia válida
     */
    static boolean valid(Path copy) {
        try {
            return hasSqliteHeader(copy) && isBotDatabase(copy);
        } catch (IOException | SQLException e) {
            return false;
        }
    }

    /**
     * Indica si el fichero tiene al menos el tamaño de una página mínima de SQLite y empieza por su cabecera.
     *
     * @param copy fichero que se comprueba
     * @return {@code true} si parece una base SQLite
     * @throws IOException si no se puede leer el fichero
     */
    private static boolean hasSqliteHeader(Path copy) throws IOException {
        if (Files.size(copy) < 512) {
            return false;
        }
        byte[] header = new byte[SQLITE_HEADER.length];
        try (var in = Files.newInputStream(copy)) {
            return in.readNBytes(header, 0, header.length) == header.length && Arrays.equals(header, SQLITE_HEADER);
        }
    }

    /**
     * Abre la base en solo lectura y comprueba que supera {@code PRAGMA quick_check} y que tiene las tablas del bot.
     *
     * @param copy fichero que se comprueba
     * @return {@code true} si es una base del bot intacta
     * @throws SQLException si no se puede abrir o consultar
     */
    private static boolean isBotDatabase(Path copy) throws SQLException {
        var config = new SQLiteConfig();
        config.setReadOnly(true);
        try (Connection db = config.createConnection("jdbc:sqlite:" + copy.toAbsolutePath());
                Statement s = db.createStatement()) {
            try (ResultSet rs = s.executeQuery("pragma quick_check")) {
                if (!rs.next() || !"ok".equalsIgnoreCase(rs.getString(1))) {
                    return false;
                }
            }
            var tables = new HashSet<String>();
            try (ResultSet rs = s.executeQuery("select name from sqlite_master where type = 'table'")) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }
            return tables.containsAll(TABLES);
        }
    }

    /**
     * Borra las copias diarias más antiguas, conservando las {@code keep} más recientes.
     *
     * @throws IOException si no se puede leer la carpeta o borrar una copia
     */
    private void prune() throws IOException {
        List<Path> copies;
        try (Stream<Path> files = Files.list(dir)) {
            copies = files.filter(p -> NAME.matcher(p.getFileName().toString()).matches())
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed())
                    .toList();
        }
        for (Path old : copies.subList(Math.min(keep, copies.size()), copies.size())) {
            Files.deleteIfExists(old);
            log.info("Copia de seguridad antigua eliminada: {}", old.getFileName());
        }
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
