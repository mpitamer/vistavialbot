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
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Configuración de la aplicación.
 *
 * <p>Se lee de {@code config/application.properties} (junto al JAR o en el directorio de trabajo). Cualquier clave
 * puede sobrescribirse con una variable de entorno en mayúsculas y con guiones bajos: {@code search.radius.km} →
 * {@code SEARCH_RADIUS_KM}. El token solo se acepta de {@code TELEGRAM_BOT_TOKEN}.
 */
public final class Config {

    /** Nombre de la clave y de la variable de entorno del token. */
    public static final String TOKEN = "TELEGRAM_BOT_TOKEN";

    private final Properties values;
    private final Path baseDir;
    private final Path file;

    /** Usar {@link #load(Map, Path...)}. */
    private Config(Properties values, Path baseDir, Path file) {
        this.values = values;
        this.baseDir = baseDir;
        this.file = file;
    }

    /** Carga la configuración buscando el fichero en {@code candidates} por orden. */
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
     */
    private static Properties withEnvironment(Properties properties, Map<String, String> env) {
        var merged = new Properties();
        merged.putAll(properties);
        for (String key : properties.stringPropertyNames()) {
            String override = env.get(key.toUpperCase().replace('.', '_'));
            if (override != null && !override.isBlank()) {
                merged.setProperty(key, override);
            }
        }
        for (String key : new String[] {"admin.chat.ids", "db.path", "language", "search.radius.km", "search.count",
                "images.ttl.seconds", "sct.enabled", "vitoria.enabled"}) {
            String override = env.get(key.toUpperCase().replace('.', '_'));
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

    /** Todas las propiedades, ya combinadas con el entorno. */
    public Properties properties() {
        return values;
    }

    /** Carpeta base para las rutas relativas (la que contiene {@code config/}). */
    public Path baseDir() {
        return baseDir;
    }

    /** Fichero de configuración leído, o {@code null} si se usan solo variables de entorno. */
    public Path file() {
        return file;
    }

    /** Token del bot, o cadena vacía si no está configurado. */
    public String token() {
        return values.getProperty(TOKEN, "").strip();
    }

    /** Valor de texto de una clave, sin espacios. */
    public String string(String key, String defaultValue) {
        return values.getProperty(key, defaultValue).strip();
    }

    /**
     * Valor entero de una clave.
     *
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

    /** Identificadores de los chats con acceso a {@code /stats} y {@code /recargar}. */
    public Set<Long> admins() {
        return Arrays.stream(values.getProperty("admin.chat.ids", "").split(","))
                .map(String::strip).filter(s -> !s.isEmpty()).map(Long::valueOf).collect(Collectors.toUnmodifiableSet());
    }

    /** Ruta de una clave; si es relativa, se resuelve respecto a {@link #baseDir()}. */
    public Path path(String key, String defaultValue) {
        Path p = Path.of(string(key, defaultValue));
        return p.isAbsolute() ? p : baseDir.resolve(p);
    }
}
