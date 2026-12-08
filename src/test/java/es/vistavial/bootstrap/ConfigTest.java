/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Pruebas de la lectura de la configuración: fichero, variables de entorno y validación de los valores. */
class ConfigTest {

    @TempDir
    Path dir;

    /**
     * Escribe {@code config/application.properties} en la carpeta temporal.
     *
     * @param lines líneas del fichero
     * @throws Exception si no se puede escribir
     */
    private void file(String... lines) throws Exception {
        Files.createDirectories(dir.resolve("config"));
        Files.write(dir.resolve("config/application.properties"), java.util.List.of(lines));
    }

    /** El entorno prevalece sobre el fichero, y el token solo se acepta del entorno o de su propia clave. */
    @Test
    void environmentOverridesTheFile() throws Exception {
        file("search.radius.km=25", "language=es");
        var config = Config.load(Map.of("SEARCH_RADIUS_KM", "40", "TELEGRAM_BOT_TOKEN", " 123:abc "), dir);
        assertEquals(40, config.integer("search.radius.km", 10, 1, 100));
        assertEquals("es", config.string("language", "en"));
        assertEquals("123:abc", config.token());
        assertEquals(dir.resolve("config/application.properties"), config.file());
    }

    /** Sin fichero (Docker), las claves principales se configuran solo con variables de entorno. */
    @Test
    void acceptsTheMainKeysFromTheEnvironmentAlone() throws Exception {
        var config = Config.load(Map.of("EUSKADI_ENABLED", "false", "BACKUP_KEEP", "3", "BACKUP_DIR", "copias",
                "TELEGRAM_REPLACE_WEBHOOK", "true", "INCIDENTS_REFRESH_SECONDS", "300", "PATH", "/usr/bin"), dir);
        assertNull(config.file());
        assertEquals("false", config.string("euskadi.enabled", "true"));
        assertEquals(3, config.integer("backup.keep", 14, 0, 365));
        assertEquals(dir.resolve("copias"), config.path("backup.dir", "data/backups"));
        assertEquals("true", config.string("telegram.replace.webhook", "false"));
        assertEquals("300", config.properties().getProperty("incidents.refresh.seconds"));
        assertNull(config.properties().getProperty("path"), "Las variables ajenas al bot no se convierten en claves");
    }

    /** Los nombres de las variables no dependen del idioma del sistema (en turco, «i» no pasa a «I»). */
    @Test
    void matchesVariablesWhateverTheSystemLocale() throws Exception {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr"));
            var config = Config.load(Map.of("IMAGES_TTL_SECONDS", "90"), dir);
            assertEquals(90, config.integer("images.ttl.seconds", 60, 10, 600));
        } finally {
            Locale.setDefault(previous);
        }
    }

    /** Un valor no válido detiene el arranque con un mensaje que nombra la clave. */
    @Test
    void rejectsInvalidValuesNamingTheKey() throws Exception {
        file("search.count=0", "images.ttl.seconds=muchos", "admin.chat.ids=12, 34,,");
        var config = Config.load(Map.of(), dir);
        var range = assertThrows(IllegalArgumentException.class, () -> config.integer("search.count", 5, 1, 10));
        assertTrue(range.getMessage().contains("search.count"), range.getMessage());
        var number = assertThrows(IllegalArgumentException.class,
                () -> config.integer("images.ttl.seconds", 60, 10, 600));
        assertTrue(number.getMessage().contains("images.ttl.seconds"), number.getMessage());
        assertEquals(Set.of(12L, 34L), config.admins());

        file("admin.chat.ids=12,yo");
        var admins = assertThrows(IllegalArgumentException.class, () -> Config.load(Map.of(), dir).admins());
        assertTrue(admins.getMessage().contains("admin.chat.ids"), admins.getMessage());
    }
}
