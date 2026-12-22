/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.persistence;

import es.vistavial.domain.Direction;
import es.vistavial.domain.Roads;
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
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Repositorio de usuarios sobre SQLite (un único fichero local).
 *
 * <p>El esquema se crea y migra automáticamente al arrancar.
 * Todas las operaciones se serializan sobre una única conexión.
 * Para atender a muchos usuarios sin convertir cada pulsación en una escritura en disco, las preferencias se
 * guardan en memoria tras leerlas y el contador de consultas se acumula en memoria: se escribe en bloque con
 * la primera consulta que llega pasado un minuto desde la escritura anterior, y también antes de leer los
 * totales, de hacer una copia de seguridad o de cerrar.
 */
public final class SqliteUserRepository implements UserRepository, AutoCloseable {

    /** Versión actual del esquema ({@code pragma user_version}). */
    private static final int SCHEMA_VERSION = 5;
    /** Antigüedad a partir de la cual se purgan los registros de avisos enviados. */
    private static final long SENT_RETENTION_SECONDS = 90L * 24 * 3600;

    /** Intervalo de escritura del contador de consultas. */
    private static final long VISIT_FLUSH_NANOS = 60_000_000_000L;

    /** Conexión única; todas las operaciones se serializan sobre ella. */
    private final Connection db;
    /** Preferencias ya leídas; se invalidan al cambiar un ajuste. */
    private final Map<Long, Preferences> preferences = new ConcurrentHashMap<>();
    /** Preferencias en memoria como máximo; al superarlo se vacía la caché (SQLite sigue siendo la fuente). */
    private static final int MAX_CACHED_PREFERENCES = 50_000; // Unos pocos MB: cabe holgadamente en cualquier PC.
    /** Usuarios que bloquearon el bot (copia en memoria de la columna {@code blocked}). */
    private final Set<Long> blocked = ConcurrentHashMap.newKeySet();
    /** Consultas acumuladas por usuario pendientes de escribir. */
    private final Map<Long, Integer> pendingVisits = new ConcurrentHashMap<>();
    /** Momento de la última escritura de las consultas. */
    private volatile long lastFlush = System.nanoTime();
    /** Radio de «Cerca de mí» de los usuarios nuevos, en km. */
    private final int defaultRadius;
    /** Número de cámaras cercanas de los usuarios nuevos. */
    private final int defaultCount;
    /** Idioma de los usuarios nuevos. */
    private final String defaultLanguage;

    /**
     * Abre (o crea) la base de datos y aplica las migraciones pendientes.
     *
     * @param file            fichero SQLite; su carpeta se crea si no existe
     * @param defaultRadius   radio de búsqueda de los usuarios nuevos, en km
     * @param defaultCount    número de cámaras cercanas de los usuarios nuevos
     * @param defaultLanguage idioma de los usuarios nuevos ({@code es} o {@code en})
     * @throws Exception si no se puede crear la carpeta, abrir la base de datos o migrar el esquema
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
     * Crea las tablas que falten y migra el esquema hasta {@link #SCHEMA_VERSION} (guardada en
     * {@code user_version}).
     * Las migraciones se aplican en una sola transacción: si algo falla, la base de datos queda como estaba.
     *
     * <ul>
     *   <li>Versión 2: lectura simplificada ({@code plain}) y fecha de alta de los usuarios.</li>
     * <li>Versión 3: identificadores de alerta que nunca se reutilizan ({@code AUTOINCREMENT}), usuarios que
     * bloquearon el bot ({@code blocked}) y estado del programador de alertas ({@code state}).</li>
     *   <li>Versión 4: grupos de favoritos ({@code fav_groups} y la columna {@code favorites.grp}).</li>
     *   <li>Versión 5: entregas de alertas pendientes ({@code pending_alarms}).</li>
     * </ul>
     *
     * @throws IllegalStateException si la base de datos es de una versión más nueva del bot: abrirla con esta
     * podría estropearla
     * @throws SQLException si falla una migración (la transacción se deshace)
     */
    private void migrate() throws SQLException {
        try (var s = db.createStatement()) {
            s.execute("pragma journal_mode=WAL");
            // Con WAL, el modo NORMAL sigue siendo seguro si la aplicación se cierra de golpe y escribe menos
            // en disco.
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
        transaction(this::repairGroups);
    }

    /**
     * Crea las tablas con el esquema actual si todavía no existen (base de datos nueva).
     *
     * @param s sentencia de la conexión, dentro de la transacción de migración
     * @throws SQLException si falla la creación
     */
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
                create table if not exists pending_alarms(
                  user integer not null,
                  k text not null,
                  alarm integer not null,
                  created integer not null default (unixepoch()),
                  primary key(user, k))""");
        s.execute("""
                create table if not exists fav_groups(
                  id integer primary key autoincrement,
                  user integer not null,
                  name text not null collate nocase,
                  unique(user, name))""");
    }

    /**
     * Migración a la versión 3.
     * SQLite reutiliza el identificador más alto de una tabla sin {@code AUTOINCREMENT} cuando se borra esa
     * fila: una alerta nueva podía heredar el identificador de una borrada y quedar silenciada si aquella ya
     * se había enviado ese día.
     * Se reconstruye la tabla con {@code AUTOINCREMENT}, empezando por encima de cualquier identificador
     * usado antes (también los que solo quedan en el registro de envíos).
     *
     * @param s sentencia de la conexión, dentro de la transacción de migración
     * @throws SQLException si falla la reconstrucción
     */
    private void migrateToVersion3(java.sql.Statement s) throws SQLException {
        if (!hasColumn("users", "blocked")) {
            s.execute("alter table users add column blocked integer not null default 0");
        }
        String sql;
        try (ResultSet r = s.executeQuery("select sql from sqlite_master where type = 'table' and name = 'alarms'")) {
            sql = r.next() ? r.getString(1) : "";
        }
        if (!sql.toLowerCase(Locale.ROOT).contains("autoincrement")) {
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

    /**
     * Indica si una tabla tiene la columna, para que las migraciones puedan repetirse sin error.
     *
     * @param table nombre de la tabla
     * @param column nombre de la columna
     * @return {@code true} si la tiene
     * @throws SQLException si falla la consulta
     */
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

    /**
     * Convierte la fila actual de un {@link ResultSet} en un objeto.
     *
     * @param <T> tipo del objeto
     */
    @FunctionalInterface
    private interface RowMapper<T> {
        /**
         * Convierte la fila actual.
         *
         * @param r resultado, situado en la fila
         * @return el objeto
         * @throws SQLException si falla la lectura de una columna
         */
        T map(ResultSet r) throws SQLException;
    }

    /**
     * Prepara una sentencia con sus parámetros.
     * Los valores siempre van como parámetros, nunca concatenados en el SQL.
     *
     * @param sql sentencia con marcadores {@code ?}
     * @param args valores de los marcadores, en orden
     * @return la sentencia preparada (quien llama debe cerrarla)
     * @throws SQLException si la sentencia no es válida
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
     * @param sql sentencia con marcadores {@code ?}
     * @param args valores de los marcadores, en orden
     * @return el número de filas afectadas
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
     * @param <T> tipo de los objetos
     * @param sql consulta con marcadores {@code ?}
     * @param mapper conversión de cada fila
     * @param args valores de los marcadores, en orden
     * @return los objetos, en el orden de la consulta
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

    /**
     * Crea el usuario con los valores por defecto si todavía no existe.
     *
     * @param id identificador de Telegram del usuario
     */
    private void ensureUser(long id) {
        execute("insert or ignore into users(id, radius, count, language, created) values(?, ?, ?, ?, unixepoch())",
                id, defaultRadius, defaultCount, defaultLanguage);
    }

    @Override
    public Preferences preferences(long user) {
        Preferences cached = preferences.get(user);
        return cached != null ? cached : loadPreferences(user);
    }

    /**
     * Lee las preferencias de la base de datos y las guarda en la caché.
     * Va bajo el mismo cerrojo que {@link #update}: si no, una lectura anterior a un cambio podría guardarse
     * en la caché después de que este la vaciara, y el valor antiguo se quedaría ahí.
     *
     * @param user identificador de Telegram del usuario
     * @return sus preferencias
     */
    private synchronized Preferences loadPreferences(long user) {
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

    /**
     * Sentido guardado; si el valor no es válido (base de datos antigua o editada), ambos sentidos.
     *
     * @param name nombre del sentido guardado
     * @return el sentido
     */
    private static Direction parseDirection(String name) {
        try {
            return Direction.valueOf(name);
        } catch (RuntimeException e) {
            return Direction.BOTH;
        }
    }

    @Override
    public synchronized void update(long user, Setting setting, Object value) {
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
        var batch = new HashMap<Long, Integer>();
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

    /**
     * Convierte una fila de {@code favorites}.
     *
     * @param r resultado, situado en la fila
     * @return el favorito
     * @throws SQLException si falla la lectura de una columna
     */
    private static Favorite favorite(ResultSet r) throws SQLException {
        return new Favorite(r.getLong("id"), r.getString("label"), r.getString("camera"), r.getString("road"),
                r.getDouble("lo"), r.getDouble("hi"), r.getLong("grp"));
    }

    @Override
    public List<Group> groups(long user) {
        return query("""
                select g.id, g.name, count(f.id) from fav_groups g join favorites f on f.grp = g.id and f.user = g.user
                where g.user = ? group by g.id order by g.name""",
                r -> new Group(r.getLong(1), r.getString(2), r.getInt(3)), user);
    }

    @Override
    public Optional<Group> group(long user, long id) {
        // Consulta propia, no un filtro de groups(): ese listado omite los grupos que aún no tienen
        // favoritos.
        return query("""
                select g.id, g.name, (select count(*) from favorites f where f.grp = g.id and f.user = g.user)
                from fav_groups g where g.user = ? and g.id = ?""",
                r -> new Group(r.getLong(1), r.getString(2), r.getInt(3)), user, id).stream().findFirst();
    }

    /** Grupos de un usuario a partir de los que se borran los vacíos antes de crear otro. */
    static final int MAX_GROUPS = 50;

    @Override
    public synchronized long addGroup(long user, String name) {
        var same = equivalentGroup(user, name, 0);
        if (same.isPresent()) {
            return same.get();
        }
        if (query("select 1 from fav_groups where user = ?", r -> 1, user).size() >= MAX_GROUPS) {
            deleteEmptyGroups(user); // Los que tienen favoritos ya están limitados por el máximo de estos.
        }
        execute("insert or ignore into fav_groups(user, name) values(?, ?)", user, name);
        return query("select id from fav_groups where user = ? and name = ?", r -> r.getLong(1), user, name).getFirst();
    }

    /**
     * Grupo del usuario (distinto de {@code except}) cuyo nombre es equivalente a {@code name}: sin
     * distinguir mayúsculas ni tildes.
     * SQLite solo compara sin mayúsculas en ASCII, así que la comparación se hace aquí.
     *
     * @param user identificador de Telegram del usuario
     * @param name nombre buscado
     * @param except grupo que no se tiene en cuenta (0 para ninguno)
     * @return el identificador del grupo, o vacío si no hay
     */
    private Optional<Long> equivalentGroup(long user, String name, long except) {
        String key = Roads.fold(name);
        return query("select id, name from fav_groups where user = ? and id <> ?",
                r -> Map.entry(r.getLong(1), r.getString(2)), user, except).stream()
                .filter(g -> Roads.fold(g.getValue()).equals(key)).map(Map.Entry::getKey).findFirst();
    }

    @Override
    public synchronized long renameGroup(long user, long id, String name) {
        long[] result = {id};
        transaction(() -> {
            var existing = equivalentGroup(user, name, id).map(List::of).orElse(List.of());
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
    public synchronized int deleteGroup(long user, long id) {
        int[] removed = {0};
        transaction(() -> {
            var ids = query("select id from favorites where grp = ? and user = ?", r -> r.getLong(1), id, user);
            ids.forEach(f -> deleteFavorite(user, f));
            execute("delete from fav_groups where id = ? and user = ?", id, user);
            removed[0] = ids.size();
        });
        return removed[0];
    }

    @Override
    public synchronized boolean setFavoriteGroup(long user, long favorite, long group) {
        boolean[] changed = {false};
        transaction(() -> {
            if (group != 0 && !ownsGroup(user, group)) {
                return; // Grupo de otro usuario o inexistente: no se cambia nada.
            }
            changed[0] = execute("update favorites set grp = ? where id = ? and user = ?", group == 0 ? null : group,
                    favorite, user) > 0;
            deleteEmptyGroups(user);
        });
        return changed[0];
    }

    /**
     * {@code true} si el grupo existe y es del usuario.
     *
     * @param user identificador de Telegram del usuario
     * @param group identificador del grupo
     * @return {@code true} si es suyo
     */
    private boolean ownsGroup(long user, long group) {
        return !query("select 1 from fav_groups where id = ? and user = ?", r -> 1, group, user).isEmpty();
    }

    @Override
    public synchronized GroupSave saveToGroup(long user, List<NewFavorite> cameras, long group) {
        int[] counts = {0, 0};
        transaction(() -> {
            if (!ownsGroup(user, group)) {
                return;
            }
            for (NewFavorite c : cameras) {
                var existing = query("select id, grp from favorites where user = ? and camera = ? and road = ? "
                        + "and lo = ? and hi = ?", r -> new long[] {r.getLong(1), r.getLong(2)}, user, c.camera(),
                        c.road(), c.pk(), c.pk());
                if (existing.isEmpty()) {
                    execute("insert into favorites(user, label, camera, road, lo, hi, grp) values(?, ?, ?, ?, ?, ?, ?)",
                            user, c.label(), c.camera(), c.road(), c.pk(), c.pk(), group);
                    counts[0]++;
                } else if (existing.getFirst()[1] != group) {
                    if (existing.getFirst()[1] != 0) {
                        counts[1]++;
                    } else {
                        counts[0]++;
                    }
                    execute("update favorites set grp = ? where id = ?", group, existing.getFirst()[0]);
                }
            }
            deleteEmptyGroups(user);
        });
        return new GroupSave(counts[0], counts[1]);
    }

    /**
     * Repara los grupos al abrir la base de datos: quita de su grupo los favoritos asignados a un grupo de
     * otro usuario o inexistente, y une los grupos de un mismo usuario con nombres equivalentes (creados por
     * versiones anteriores).
     */
    private void repairGroups() {
        execute("update favorites set grp = null where grp is not null and not exists "
                + "(select 1 from fav_groups g where g.id = favorites.grp and g.user = favorites.user)");
        var all = query("select id, user, name from fav_groups order by id",
                r -> new Object[] {r.getLong(1), r.getLong(2), r.getString(3)});
        var seen = new HashMap<String, Long>();
        for (Object[] g : all) {
            String key = g[1] + "|" + Roads.fold((String) g[2]);
            Long keep = seen.putIfAbsent(key, (Long) g[0]);
            if (keep != null) {
                execute("update favorites set grp = ? where grp = ?", keep, g[0]);
                execute("delete from fav_groups where id = ?", g[0]);
            }
        }
    }

    /**
     * Elimina los grupos del usuario que se han quedado sin favoritos.
     *
     * @param user identificador de Telegram del usuario
     */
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
            deleteFavorite(user, id);
            deleteEmptyGroups(user);
        });
    }

    /**
     * Borra un favorito y lo quita de las alertas que lo incluían; las que se quedan vacías dejan de tener
     * sentido y se eliminan.
     * Se llama dentro de una transacción.
     *
     * @param user identificador de Telegram del usuario
     * @param id identificador del favorito
     */
    private void deleteFavorite(long user, long id) {
        execute("delete from favorites where id = ? and user = ?", id, user);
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

    /**
     * Ejecuta varias operaciones en una transacción: o se aplican todas o ninguna.
     *
     * @param work operaciones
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

    /**
     * Serializa una lista de identificadores como texto separado por comas.
     *
     * @param ids identificadores
     * @return el texto, p. ej. {@code "3,7,12"}
     */
    private static String join(List<Long> ids) {
        return ids.stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    /**
     * Convierte una fila de {@code alarms}.
     *
     * @param r resultado, situado en la fila
     * @return la alerta
     * @throws SQLException si falla la lectura de una columna
     */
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
    public void addPendingAlarms(List<PendingAlarm> due, String stateKey, String stateValue) {
        transaction(() -> {
            for (PendingAlarm p : due) {
                execute("insert or ignore into pending_alarms(user, k, alarm, created) values(?, ?, ?, ?)", p.user(),
                        p.key(), p.alarm(), p.created());
            }
            saveState(stateKey, stateValue);
        });
    }

    @Override
    public List<PendingAlarm> pendingAlarms() {
        return query("select user, k, alarm, created from pending_alarms order by created",
                r -> new PendingAlarm(r.getLong(1), r.getString(2), r.getLong(3), r.getLong(4)));
    }

    @Override
    public void removePendingAlarm(long user, String key) {
        execute("delete from pending_alarms where user = ? and k = ?", user, key);
    }

    @Override
    public boolean wasSent(long user, String key) {
        return !query("select 1 from sent where user = ? and k = ?", r -> 1, user, key).isEmpty();
    }

    @Override
    public Set<String> sentKeys(long user, String prefix) {
        if (prefix.isEmpty()) {
            return Set.copyOf(query("select k from sent where user = ?", r -> r.getString(1), user));
        }
        // Rango de claves en lugar de LIKE: aprovecha la clave primaria (user, k).
        String end = prefix.substring(0, prefix.length() - 1) + (char) (prefix.charAt(prefix.length() - 1) + 1);
        return Set.copyOf(query("select k from sent where user = ? and k >= ? and k < ?", r -> r.getString(1), user,
                prefix, end));
    }

    @Override
    public Map<Long, List<Favorite>> warningFavorites() {
        var result = new HashMap<Long, List<Favorite>>();
        query("""
                select f.* from favorites f join users u on u.id = f.user
                where u.warnings = 1 and u.accepted = 1 and u.blocked = 0 order by f.user, f.id""", r -> {
                    result.computeIfAbsent(r.getLong("user"), k -> new ArrayList<>()).add(favorite(r));
                    return 1;
                });
        return result;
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
    public boolean isBlocked(long user) {
        return blocked.contains(user);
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

    /**
     * Copia completa y coherente de la base de datos en {@code target}, sin detener el bot: SQLite la escribe
     * a partir de una lectura consistente ({@code VACUUM INTO}), incluido lo que aún está en el registro WAL.
     * Antes se guardan las consultas acumuladas en memoria.
     *
     * @param target fichero de destino, que no debe existir
     * @throws SQLException si no se puede escribir la copia
     */
    public synchronized void backup(Path target) throws SQLException {
        flushVisits();
        try (PreparedStatement s = db.prepareStatement("vacuum into ?")) {
            s.setString(1, target.toAbsolutePath().toString());
            s.execute();
        }
    }

    @Override
    public synchronized void close() throws SQLException {
        try {
            flushVisits();
        } finally {
            db.close();
        }
    }
}
