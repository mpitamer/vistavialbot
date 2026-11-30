/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.persistence;

import es.vistavial.domain.Direction;
import es.vistavial.ports.UserRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Repositorio de usuarios sobre SQLite (un único fichero local).
 *
 * <p>El esquema se crea y migra automáticamente al arrancar. Todas las operaciones se serializan sobre una única
 * conexión. Para atender a muchos usuarios sin convertir cada pulsación en una escritura en disco, las preferencias
 * se guardan en memoria tras leerlas y el contador de consultas se acumula y se escribe en bloque cada minuto.
 */
public final class SqliteUserRepository implements UserRepository, AutoCloseable {

    /** Versión actual del esquema ({@code pragma user_version}). */
    private static final int SCHEMA_VERSION = 2;
    /** Antigüedad a partir de la cual se purgan los registros de avisos enviados. */
    private static final long SENT_RETENTION_SECONDS = 90L * 24 * 3600;

    /** Intervalo de escritura del contador de consultas. */
    private static final long VISIT_FLUSH_NANOS = 60_000_000_000L;

    /** Conexión única; todas las operaciones se serializan sobre ella. */
    private final Connection db;
    /** Preferencias ya leídas; se invalidan al cambiar un ajuste. */
    private final Map<Long, Preferences> preferences = new ConcurrentHashMap<>();
    /** Consultas acumuladas por usuario pendientes de escribir. */
    private final Map<Long, Integer> pendingVisits = new ConcurrentHashMap<>();
    /** Momento de la última escritura de las consultas. */
    private volatile long lastFlush = System.nanoTime();
    private final int defaultRadius;
    private final int defaultCount;
    private final String defaultLanguage;

    /**
     * Abre (o crea) la base de datos y aplica las migraciones pendientes.
     *
     * @param file            fichero SQLite; su carpeta se crea si no existe
     * @param defaultRadius   radio de búsqueda de los usuarios nuevos, en km
     * @param defaultCount    número de cámaras cercanas de los usuarios nuevos
     * @param defaultLanguage idioma de los usuarios nuevos ({@code es} o {@code en})
     */
    public SqliteUserRepository(Path file, int defaultRadius, int defaultCount, String defaultLanguage)
            throws Exception {
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        this.db = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
        this.defaultRadius = defaultRadius;
        this.defaultCount = defaultCount;
        this.defaultLanguage = defaultLanguage;
        migrate();
    }

    /**
     * Crea las tablas que falten y migra el esquema hasta {@link #SCHEMA_VERSION} (guardada en {@code user_version}).
     * También purga los registros de avisos enviados con más de 90 días.
     */
    private void migrate() throws SQLException {
        try (var s = db.createStatement()) {
            s.execute("pragma journal_mode=WAL");
            // Con WAL, el modo NORMAL sigue siendo seguro si la aplicación se cierra de golpe y escribe menos en disco.
            s.execute("pragma synchronous=NORMAL");
            s.execute("pragma busy_timeout=5000");
            s.execute("pragma foreign_keys=ON");
            s.execute("""
                    create table if not exists users(
                      id integer primary key,
                      accepted integer not null default 0,
                      radius integer,
                      count integer,
                      direction text not null default 'BOTH',
                      language text,
                      warnings integer not null default 0,
                      visits integer not null default 0)""");
            s.execute("""
                    create table if not exists favorites(
                      id integer primary key,
                      user integer not null,
                      label text not null,
                      camera text not null default '',
                      road text not null,
                      lo real not null,
                      hi real not null,
                      unique(user, camera, road, lo, hi))""");
            s.execute("""
                    create table if not exists alarms(
                      id integer primary key,
                      user integer not null,
                      clock text not null,
                      days text not null,
                      favorites text not null)""");
            s.execute("""
                    create table if not exists sent(
                      user integer not null,
                      k text not null,
                      created integer not null default (unixepoch()),
                      primary key(user, k))""");
            int version;
            try (ResultSet r = s.executeQuery("pragma user_version")) {
                version = r.getInt(1);
            }
            if (version < 2) {
                if (!hasColumn("users", "plain")) {
                    s.execute("alter table users add column plain integer not null default 0");
                }
                if (!hasColumn("users", "created")) {
                    s.execute("alter table users add column created integer");
                }
            }
            s.execute("pragma user_version=" + SCHEMA_VERSION);
            s.execute("create index if not exists favorites_user on favorites(user)");
            s.execute("create index if not exists alarms_user on alarms(user)");
            s.execute("delete from sent where created < unixepoch() - " + SENT_RETENTION_SECONDS);
        }
    }

    /** Indica si una tabla tiene la columna, para que las migraciones puedan repetirse sin error. */
    private boolean hasColumn(String table, String column) throws SQLException {
        try (var s = db.createStatement(); ResultSet r = s.executeQuery("pragma table_info(" + table + ")")) {
            while (r.next()) {
                if (r.getString("name").equalsIgnoreCase(column)) {
                    return true;
                }
            }
            return false;
        }
    }

    /** Convierte la fila actual de un {@link ResultSet} en un objeto. */
    @FunctionalInterface
    private interface RowMapper<T> {
        T map(ResultSet r) throws SQLException;
    }

    /**
     * Prepara una sentencia con sus parámetros. Los valores siempre van como parámetros, nunca concatenados en el SQL.
     */
    private PreparedStatement prepare(String sql, Object... args) throws SQLException {
        var statement = db.prepareStatement(sql);
        for (int i = 0; i < args.length; i++) {
            statement.setObject(i + 1, args[i]);
        }
        return statement;
    }

    /**
     * Ejecuta una sentencia de modificación y devuelve las filas afectadas.
     *
     * @throws IllegalStateException si falla la base de datos
     */
    private synchronized int execute(String sql, Object... args) {
        try (var s = prepare(sql, args)) {
            return s.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Error de base de datos", e);
        }
    }

    /**
     * Ejecuta una consulta y convierte cada fila con {@code mapper}.
     *
     * @throws IllegalStateException si falla la base de datos
     */
    private synchronized <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
        try (var s = prepare(sql, args); ResultSet r = s.executeQuery()) {
            var rows = new ArrayList<T>();
            while (r.next()) {
                rows.add(mapper.map(r));
            }
            return rows;
        } catch (SQLException e) {
            throw new IllegalStateException("Error de base de datos", e);
        }
    }

    /** Crea el usuario con los valores por defecto si todavía no existe. */
    private void ensureUser(long id) {
        execute("insert or ignore into users(id, radius, count, language, created) values(?, ?, ?, ?, unixepoch())",
                id, defaultRadius, defaultCount, defaultLanguage);
    }

    @Override
    public Preferences preferences(long user) {
        Preferences cached = preferences.get(user);
        if (cached != null) {
            return cached;
        }
        ensureUser(user);
        Preferences loaded = query("select * from users where id = ?", r -> new Preferences(
                r.getBoolean("accepted"),
                r.getInt("radius"),
                r.getInt("count"),
                parseDirection(r.getString("direction")),
                r.getString("language"),
                r.getBoolean("warnings"),
                r.getBoolean("plain")), user).getFirst();
        preferences.put(user, loaded);
        return loaded;
    }

    /** Sentido guardado; si el valor no es válido (base de datos antigua o editada), ambos sentidos. */
    private static Direction parseDirection(String name) {
        try {
            return Direction.valueOf(name);
        } catch (RuntimeException e) {
            return Direction.BOTH;
        }
    }

    @Override
    public void update(long user, Setting setting, Object value) {
        ensureUser(user);
        Object stored = value instanceof Boolean b ? (b ? 1 : 0) : value instanceof Enum<?> e ? e.name() : value;
        // El nombre de columna procede de un enum cerrado, nunca de la entrada del usuario.
        execute("update users set " + setting.column() + " = ? where id = ?", stored, user);
        preferences.remove(user);
    }

    @Override
    public void recordVisit(long user) {
        pendingVisits.merge(user, 1, Integer::sum);
        if (System.nanoTime() - lastFlush > VISIT_FLUSH_NANOS) {
            flushVisits();
        }
    }

    /** Escribe en una sola transacción las consultas acumuladas desde la última vez. */
    synchronized void flushVisits() {
        lastFlush = System.nanoTime();
        if (pendingVisits.isEmpty()) {
            return;
        }
        try {
            db.setAutoCommit(false);
            try (var s = db.prepareStatement("update users set visits = visits + ? where id = ?")) {
                for (Long user : List.copyOf(pendingVisits.keySet())) {
                    Integer n = pendingVisits.remove(user);
                    if (n != null) {
                        s.setInt(1, n);
                        s.setLong(2, user);
                        s.addBatch();
                    }
                }
                s.executeBatch();
            }
            db.commit();
        } catch (SQLException e) {
            throw new IllegalStateException("Error de base de datos", e);
        } finally {
            try {
                db.setAutoCommit(true);
            } catch (SQLException ignored) {
                // La conexión se cerrará al detener el bot.
            }
        }
    }

    /** Convierte una fila de {@code favorites}. */
    private static Favorite favorite(ResultSet r) throws SQLException {
        return new Favorite(r.getLong("id"), r.getString("label"), r.getString("camera"), r.getString("road"),
                r.getDouble("lo"), r.getDouble("hi"));
    }

    @Override
    public List<Favorite> favorites(long user) {
        return query("select * from favorites where user = ? order by id", SqliteUserRepository::favorite, user);
    }

    @Override
    public Optional<Favorite> favorite(long user, long id) {
        return query("select * from favorites where user = ? and id = ?", SqliteUserRepository::favorite, user, id)
                .stream().findFirst();
    }

    @Override
    public synchronized long addFavorite(long user, String label, String camera, String road, double lo, double hi) {
        execute("insert or ignore into favorites(user, label, camera, road, lo, hi) values(?, ?, ?, ?, ?, ?)",
                user, label, camera, road, lo, hi);
        return query("select id from favorites where user = ? and camera = ? and road = ? and lo = ? and hi = ?",
                r -> r.getLong(1), user, camera, road, lo, hi).getFirst();
    }

    @Override
    public void renameFavorite(long user, long id, String label) {
        execute("update favorites set label = ? where id = ? and user = ?", label, id, user);
    }

    @Override
    public synchronized void removeFavorite(long user, long id) {
        execute("delete from favorites where id = ? and user = ?", id, user);
        // Las alertas que solo contenían este favorito dejan de tener sentido.
        for (Alarm alarm : alarms(user)) {
            if (alarm.favorites().contains(id)) {
                var remaining = alarm.favorites().stream().filter(f -> f != id).toList();
                if (remaining.isEmpty()) {
                    removeAlarm(user, alarm.id());
                } else {
                    execute("update alarms set favorites = ? where id = ?", join(remaining), alarm.id());
                }
            }
        }
    }

    /** Serializa una lista de identificadores como texto separado por comas. */
    private static String join(List<Long> ids) {
        return ids.stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    /** Convierte una fila de {@code alarms}. */
    private static Alarm alarm(ResultSet r) throws SQLException {
        String favorites = r.getString("favorites");
        return new Alarm(r.getLong("id"), r.getLong("user"), r.getString("clock"), r.getString("days"),
                favorites.isBlank() ? List.of() : Arrays.stream(favorites.split(",")).map(Long::valueOf).toList());
    }

    @Override
    public void addAlarm(long user, String clock, String days, List<Long> favorites) {
        execute("insert into alarms(user, clock, days, favorites) values(?, ?, ?, ?)", user, clock, days,
                join(favorites));
    }

    @Override
    public List<Alarm> alarms() {
        return query("select * from alarms order by clock", SqliteUserRepository::alarm);
    }

    @Override
    public List<Alarm> alarms(long user) {
        return query("select * from alarms where user = ? order by clock", SqliteUserRepository::alarm, user);
    }

    @Override
    public void removeAlarm(long user, long id) {
        execute("delete from alarms where id = ? and user = ?", id, user);
    }

    @Override
    public boolean wasSent(long user, String key) {
        return !query("select 1 from sent where user = ? and k = ?", r -> 1, user, key).isEmpty();
    }

    @Override
    public void markSent(long user, String key) {
        execute("insert or ignore into sent(user, k) values(?, ?)", user, key);
    }

    @Override
    public List<Long> warningSubscribers() {
        return query("select id from users where warnings = 1 and accepted = 1", r -> r.getLong(1));
    }

    @Override
    public long[] totals() {
        flushVisits();
        return query("""
                select (select count(*) from users), (select coalesce(sum(visits), 0) from users),
                       (select count(*) from favorites), (select count(*) from alarms)""",
                r -> new long[] {r.getLong(1), r.getLong(2), r.getLong(3), r.getLong(4)}).getFirst();
    }

    @Override
    public synchronized void close() throws SQLException {
        flushVisits();
        db.close();
    }
}
