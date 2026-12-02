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
    private static final int SCHEMA_VERSION = 4;
    /** Antigüedad a partir de la cual se purgan los registros de avisos enviados. */
    private static final long SENT_RETENTION_SECONDS = 90L * 24 * 3600;

    /** Intervalo de escritura del contador de consultas. */
    private static final long VISIT_FLUSH_NANOS = 60_000_000_000L;

    /** Conexión única; todas las operaciones se serializan sobre ella. */
    private final Connection db;
    /** Preferencias ya leídas; se invalidan al cambiar un ajuste. */
    private final Map<Long, Preferences> preferences = new ConcurrentHashMap<>();
    /** Preferencias en memoria como máximo; al superarlo se vacía la caché (SQLite sigue siendo la fuente). */
    private static final int MAX_CACHED_PREFERENCES = 10_000;
    /** Usuarios que bloquearon el bot (copia en memoria de la columna {@code blocked}). */
    private final java.util.Set<Long> blocked = ConcurrentHashMap.newKeySet();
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
        try {
            migrate();
        } catch (SQLException | RuntimeException e) {
            db.close(); // No se deja abierta (y bloqueada) una base de datos que no se puede usar.
            throw e;
        }
    }

    /**
     * Crea las tablas que falten y migra el esquema hasta {@link #SCHEMA_VERSION} (guardada en {@code user_version}).
     * Las migraciones se aplican en una sola transacción: si algo falla, la base de datos queda como estaba.
     *
     * <ul>
     *   <li>Versión 2: lectura simplificada ({@code plain}) y fecha de alta de los usuarios.</li>
     *   <li>Versión 3: identificadores de alerta que nunca se reutilizan ({@code AUTOINCREMENT}), usuarios que
     *       bloquearon el bot ({@code blocked}) y estado del programador de alertas ({@code state}).</li>
     *   <li>Versión 4: grupos de favoritos ({@code fav_groups} y la columna {@code favorites.grp}).</li>
     * </ul>
     *
     * @throws IllegalStateException si la base de datos es de una versión más nueva del bot: abrirla con esta podría
     *                               estropearla
     */
    private void migrate() throws SQLException {
        try (var s = db.createStatement()) {
            s.execute("pragma journal_mode=WAL");
            // Con WAL, el modo NORMAL sigue siendo seguro si la aplicación se cierra de golpe y escribe menos en disco.
            s.execute("pragma synchronous=NORMAL");
            s.execute("pragma busy_timeout=5000");
            s.execute("pragma foreign_keys=ON");
            int version;
            try (ResultSet r = s.executeQuery("pragma user_version")) {
                version = r.getInt(1);
            }
            if (version > SCHEMA_VERSION) {
                throw new IllegalStateException("La base de datos es de una versión más nueva de Vista Vial (esquema "
                        + version + "); actualiza el bot antes de usarla");
            }
            db.setAutoCommit(false);
            try {
                createTables(s);
                if (version < 2) {
                    if (!hasColumn("users", "plain")) {
                        s.execute("alter table users add column plain integer not null default 0");
                    }
                    if (!hasColumn("users", "created")) {
                        s.execute("alter table users add column created integer");
                    }
                }
                if (version < 3) {
                    migrateToVersion3(s);
                }
                if (version < 4 && !hasColumn("favorites", "grp")) {
                    // Al borrar un grupo, sus favoritos se conservan sin grupo.
                    s.execute("alter table favorites add column grp integer references fav_groups(id) on delete set null");
                }
                s.execute("pragma user_version=" + SCHEMA_VERSION);
                s.execute("create index if not exists favorites_user on favorites(user)");
                s.execute("create index if not exists alarms_user on alarms(user)");
                db.commit();
            } catch (SQLException | RuntimeException e) {
                db.rollback();
                throw e;
            } finally {
                db.setAutoCommit(true);
            }
            try (ResultSet r = s.executeQuery("select id from users where blocked = 1")) {
                while (r.next()) {
                    blocked.add(r.getLong(1));
                }
            }
        }
        purgeSent();
    }

    /** Crea las tablas con el esquema actual si todavía no existen (base de datos nueva). */
    private static void createTables(java.sql.Statement s) throws SQLException {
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
                  id integer primary key autoincrement,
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
        s.execute("create table if not exists state(k text primary key, v text not null)");
        s.execute("""
                create table if not exists fav_groups(
                  id integer primary key autoincrement,
                  user integer not null,
                  name text not null collate nocase,
                  unique(user, name))""");
    }

    /**
     * Migración a la versión 3. SQLite reutiliza el identificador más alto de una tabla sin {@code AUTOINCREMENT}
     * cuando se borra esa fila: una alerta nueva podía heredar el identificador de una borrada y quedar silenciada si
     * aquella ya se había enviado ese día. Se reconstruye la tabla con {@code AUTOINCREMENT}, empezando por encima de
     * cualquier identificador usado antes (también los que solo quedan en el registro de envíos).
     */
    private void migrateToVersion3(java.sql.Statement s) throws SQLException {
        if (!hasColumn("users", "blocked")) {
            s.execute("alter table users add column blocked integer not null default 0");
        }
        String sql;
        try (ResultSet r = s.executeQuery("select sql from sqlite_master where type = 'table' and name = 'alarms'")) {
            sql = r.next() ? r.getString(1) : "";
        }
        if (!sql.toLowerCase(java.util.Locale.ROOT).contains("autoincrement")) {
            s.execute("""
                    create table alarms_v3(
                      id integer primary key autoincrement,
                      user integer not null,
                      clock text not null,
                      days text not null,
                      favorites text not null)""");
            s.execute("insert into alarms_v3(id, user, clock, days, favorites) select id, user, clock, days, favorites "
                    + "from alarms");
            s.execute("drop table alarms");
            s.execute("alter table alarms_v3 rename to alarms");
        }
        long used;
        try (ResultSet r = s.executeQuery("""
                select max(coalesce((select max(id) from alarms), 0),
                           coalesce((select max(cast(substr(k, 7, instr(substr(k, 7), ':') - 1) as integer))
                                     from sent where k like 'alarm:%'), 0))""")) {
            used = r.getLong(1);
        }
        s.execute("delete from sqlite_sequence where name = 'alarms'");
        s.execute("insert into sqlite_sequence(name, seq) values('alarms', " + used + ")");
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
        if (preferences.size() >= MAX_CACHED_PREFERENCES) {
            preferences.clear();
        }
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
        // Se retira el lote de la memoria; si la escritura falla, se devuelve para el siguiente intento.
        var batch = new java.util.HashMap<Long, Integer>();
        for (Long user : List.copyOf(pendingVisits.keySet())) {
            Integer n = pendingVisits.remove(user);
            if (n != null) {
                batch.put(user, n);
            }
        }
        try {
            db.setAutoCommit(false);
            try (var s = db.prepareStatement("update users set visits = visits + ? where id = ?")) {
                for (var entry : batch.entrySet()) {
                    s.setInt(1, entry.getValue());
                    s.setLong(2, entry.getKey());
                    s.addBatch();
                }
                s.executeBatch();
            }
            db.commit();
        } catch (SQLException e) {
            try {
                db.rollback();
            } catch (SQLException ignored) {
                // Se informa del error original.
            }
            batch.forEach((user, n) -> pendingVisits.merge(user, n, Integer::sum));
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
                r.getDouble("lo"), r.getDouble("hi"), r.getLong("grp"));
    }

    @Override
    public List<Group> groups(long user) {
        return query("""
                select g.id, g.name, count(f.id) from fav_groups g join favorites f on f.grp = g.id
                where g.user = ? group by g.id order by g.name""",
                r -> new Group(r.getLong(1), r.getString(2), r.getInt(3)), user);
    }

    @Override
    public Optional<Group> group(long user, long id) {
        return groups(user).stream().filter(g -> g.id() == id).findFirst();
    }

    @Override
    public synchronized long addGroup(long user, String name) {
        execute("insert or ignore into fav_groups(user, name) values(?, ?)", user, name);
        return query("select id from fav_groups where user = ? and name = ?", r -> r.getLong(1), user, name).getFirst();
    }

    @Override
    public synchronized long renameGroup(long user, long id, String name) {
        long[] result = {id};
        transaction(() -> {
            var existing = query("select id from fav_groups where user = ? and name = ? and id <> ?",
                    r -> r.getLong(1), user, name, id);
            if (existing.isEmpty()) {
                execute("update fav_groups set name = ? where id = ? and user = ?", name, id, user);
            } else {
                // Ya había un grupo con ese nombre: se unen en él.
                result[0] = existing.getFirst();
                execute("update favorites set grp = ? where grp = ? and user = ?", result[0], id, user);
                execute("delete from fav_groups where id = ? and user = ?", id, user);
            }
        });
        return result[0];
    }

    @Override
    public synchronized void removeGroup(long user, long id) {
        transaction(() -> {
            execute("update favorites set grp = null where grp = ? and user = ?", id, user);
            execute("delete from fav_groups where id = ? and user = ?", id, user);
        });
    }

    @Override
    public synchronized void setFavoriteGroup(long user, long favorite, long group) {
        transaction(() -> {
            execute("update favorites set grp = ? where id = ? and user = ?", group == 0 ? null : group, favorite,
                    user);
            deleteEmptyGroups(user);
        });
    }

    /** Elimina los grupos del usuario que se han quedado sin favoritos. */
    private void deleteEmptyGroups(long user) {
        execute("delete from fav_groups where user = ? and id not in "
                + "(select grp from favorites where user = ? and grp is not null)", user, user);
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
        // Una sola transacción: un cierre a mitad no puede dejar alertas que apunten a un favorito borrado.
        transaction(() -> {
            execute("delete from favorites where id = ? and user = ?", id, user);
            deleteEmptyGroups(user);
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
        });
    }

    /**
     * Ejecuta varias operaciones en una transacción: o se aplican todas o ninguna.
     *
     * @throws IllegalStateException si falla la base de datos (tras deshacer los cambios)
     */
    private synchronized void transaction(Runnable work) {
        try {
            db.setAutoCommit(false);
            try {
                work.run();
                db.commit();
            } catch (RuntimeException e) {
                db.rollback();
                throw e;
            } finally {
                db.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Error de base de datos", e);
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
        return query("select a.* from alarms a join users u on u.id = a.user where u.blocked = 0 order by a.clock",
                SqliteUserRepository::alarm);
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
        return query("select id from users where warnings = 1 and accepted = 1 and blocked = 0", r -> r.getLong(1));
    }

    @Override
    public void setBlocked(long user, boolean value) {
        // Solo se escribe si cambia: se llama con cada mensaje del usuario.
        if (value ? blocked.add(user) : blocked.remove(user)) {
            execute("update users set blocked = ? where id = ?", value ? 1 : 0, user);
        }
    }

    @Override
    public Optional<String> state(String key) {
        return query("select v from state where k = ?", r -> r.getString(1), key).stream().findFirst();
    }

    @Override
    public void saveState(String key, String value) {
        execute("insert into state(k, v) values(?, ?) on conflict(k) do update set v = excluded.v", key, value);
    }

    @Override
    public void purgeSent() {
        execute("delete from sent where created < unixepoch() - " + SENT_RETENTION_SECONDS);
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
