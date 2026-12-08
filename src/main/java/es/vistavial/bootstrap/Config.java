/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.bootstrap;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Configuración de la aplicación.
 *
 * <p>Se lee de {@code config/application.properties} (junto al JAR o en el directorio de trabajo). Las claves del
 * fichero, y las de {@link #ENVIRONMENT_KEYS} aunque falten en él (como en Docker, donde no hay fichero), pueden
 * sobrescribirse con una variable de entorno en mayúsculas y con guiones bajos: {@code search.radius.km} →
 * {@code SEARCH_RADIUS_KM}. El token se acepta de la variable {@code TELEGRAM_BOT_TOKEN} o de la clave del mismo
 * nombre en el fichero.
 */
public final class Config {

    /** Nombre de la clave y de la variable de entorno del token. */
    public static final String TOKEN = "TELEGRAM_BOT_TOKEN";

    /**
     * Claves que se aceptan de las variables de entorno aunque no estén en el fichero: las documentadas en
     * {@code config/application.properties.example} y las de las copias de seguridad y del webhook.
     */
    static final List<String> ENVIRONMENT_KEYS = List.of("admin.chat.ids", "db.path", "language",
            "search.radius.km", "search.count", "images.ttl.seconds", "cameras.refresh.seconds",
            "incidents.refresh.seconds", "panels.refresh.seconds", "panel.locations.refresh.seconds", "sct.enabled",
            "euskadi.enabled", "vitoria.enabled", "backup.dir", "backup.keep", "telegram.replace.webhook");

    /** Propiedades del fichero combinadas con las variables de entorno. */
    private final Properties values;
    /** Carpeta base de las rutas relativas. */
    private final Path baseDir;
    /** Fichero leído, o {@code null}. */
    private final Path file;

    /**
     * Usar {@link #load(Map, Path...)}.
     *
     * @param values propiedades combinadas
     * @param baseDir carpeta base de las rutas relativas
     * @param file fichero leído, o {@code null}
     */
    private Config(Properties values, Path baseDir, Path file) {
        this.values = values;
        this.baseDir = baseDir;
        this.file = file;
    }

    /**
     * Carga la configuración buscando el fichero en {@code candidates} por orden.
     *
     * @param env variables de entorno
     * @param candidates carpetas en las que se busca {@code config/application.properties}, por orden de preferencia
     *         (la primera es la carpeta base si no se encuentra el fichero)
     * @return la configuración
     * @throws IOException si el fichero existe pero no se puede leer
     */
    public static Config load(Map<String, String> env, Path... candidates) throws IOException {
        for (Path base : candidates) {
            Path file = base.resolve("config/application.properties");
            if (Files.isRegularFile(file)) {
                var properties = new Properties();
                try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    properties.load(reader);
                }
                return new Config(withEnvironment(properties, env), base, file);
            }
        }
        return new Config(withEnvironment(new Properties(), env), candidates[0], null);
    }

    /**
     * Aplica las variables de entorno sobre las propiedades del fichero: las claves presentes en el fichero, las
     * principales aunque no lo estén, y el token.
     *
     * @param properties propiedades del fichero
     * @param env variables de entorno
     * @return las propiedades combinadas
     */
    private static Properties withEnvironment(Properties properties, Map<String, String> env) {
        var merged = new Properties();
        merged.putAll(properties);
        var keys = new HashSet<>(properties.stringPropertyNames());
        keys.addAll(ENVIRONMENT_KEYS);
        for (String key : keys) {
            // Locale.ROOT: con el idioma turco, «i».toUpperCase() daría «İ» y la variable no se encontraría.
            String override = env.get(key.toUpperCase(Locale.ROOT).replace('.', '_'));
            if (override != null && !override.isBlank()) {
                merged.setProperty(key, override);
            }
        }
        String token = env.get(TOKEN);
        if (token != null && !token.isBlank()) {
            merged.setProperty(TOKEN, token);
        }
        return merged;
    }

    /**
     * Todas las propiedades, ya combinadas con el entorno.
     *
     * @return las propiedades
     */
    public Properties properties() {
        return values;
    }

    /**
     * Carpeta base para las rutas relativas (la que contiene {@code config/}).
     *
     * @return la carpeta base
     */
    public Path baseDir() {
        return baseDir;
    }

    /**
     * Fichero de configuración leído, o {@code null} si se usan solo variables de entorno.
     *
     * @return el fichero, o {@code null}
     */
    public Path file() {
        return file;
    }

    /**
     * Token del bot, o cadena vacía si no está configurado.
     *
     * @return el token (nunca se registra ni se muestra)
     */
    public String token() {
        return values.getProperty(TOKEN, "").strip();
    }

    /**
     * Valor de texto de una clave, sin espacios.
     *
     * @param key clave
     * @param defaultValue valor si no se configura
     * @return el valor
     */
    public String string(String key, String defaultValue) {
        return values.getProperty(key, defaultValue).strip();
    }

    /**
     * Valor entero de una clave.
     *
     * @param key clave
     * @param defaultValue valor si no se configura
     * @param min mínimo admitido
     * @param max máximo admitido
     * @return el valor
     * @throws IllegalArgumentException si no es un número o está fuera de {@code [min, max]}: un error de configuración
     * debe detener el arranque con un mensaje claro, no ignorarse
     */
    public int integer(String key, int defaultValue, int min, int max) {
        String raw = values.getProperty(key);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            int value = Integer.parseInt(raw.strip());
            if (value < min || value > max) {
                throw new IllegalArgumentException(key + " debe estar entre " + min + " y " + max);
            }
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " debe ser un número entero", e);
        }
    }

    /**
     * Identificadores de los chats con acceso a {@code /stats} y {@code /recargar}.
     *
     * @return los identificadores (vacío si no se configura ninguno)
     * @throws IllegalArgumentException si algún elemento de la lista no es un número
     */
    public Set<Long> admins() {
        try {
            return Arrays.stream(values.getProperty("admin.chat.ids", "").split(",")).map(String::strip)
                    .filter(s -> !s.isEmpty()).map(Long::valueOf).collect(Collectors.toUnmodifiableSet());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("admin.chat.ids debe ser una lista de números separados por comas", e);
        }
    }

    /**
     * Ruta de una clave; si es relativa, se resuelve respecto a {@link #baseDir()}.
     *
     * @param key clave
     * @param defaultValue ruta si no se configura
     * @return la ruta, resuelta respecto a la carpeta base si es relativa
     */
    public Path path(String key, String defaultValue) {
        Path p = Path.of(string(key, defaultValue));
        return p.isAbsolute() ? p : baseDir.resolve(p);
    }
}
