/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import es.vistavial.adapters.telegram.TelegramClient.TelegramException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Pruebas del arranque que no tocan Telegram ni el sistema. */
class MainTest {

    @TempDir
    Path dir;

    /** Ejecutado desde {@code target/classes}, la carpeta de instalación es la raíz del proyecto, no {@code target}. */
    @Test
    void installDirIsTheProjectRootWhenRunFromTarget() throws Exception {
        Path dir = Main.installDir();
        assertTrue(dir.isAbsolute(), dir.toString());
        assertTrue(Files.isRegularFile(dir.resolve("pom.xml")), "Raíz del proyecto: " + dir);
        assertEquals(Path.of("").toAbsolutePath(), dir, "Maven ejecuta las pruebas desde la raíz del proyecto");
    }

    /** Los errores de Telegram más habituales al arrancar se explican con lo que hay que hacer. */
    @Test
    void explainsTelegramErrors() {
        assertTrue(Main.telegramError(new TelegramException(401, "Unauthorized")).contains("TELEGRAM_BOT_TOKEN"));
        assertTrue(Main.telegramError(new TelegramException(404, "Not Found")).contains("rechazado el token"));
        assertTrue(Main.telegramError(new TelegramException(409, "Conflict")).contains("otra instancia"));
        assertEquals("Error de Telegram: Telegram 500: caído",
                Main.telegramError(new TelegramException(500, "caído")));
    }

    /** Sin un token con el formato de la Bot API no se arranca, y el error dice dónde ponerlo. */
    @Test
    void requiresAWellFormedToken() {
        Main.requireToken("12345:" + "a".repeat(30));
        var missing = assertThrows(IllegalArgumentException.class, () -> Main.requireToken(""));
        assertTrue(missing.getMessage().contains("TELEGRAM_BOT_TOKEN"));
        assertThrows(IllegalArgumentException.class, () -> Main.requireToken("1234:" + "a".repeat(30)));
        assertThrows(IllegalArgumentException.class, () -> Main.requireToken("12345:" + "a".repeat(29)));
    }

    /** Un webhook de otro despliegue solo se quita si la configuración lo permite. */
    @Test
    void replacesAWebhookOnlyWhenAllowed() {
        assertFalse(Main.replaceWebhook("", false), "Sin webhook no hay nada que quitar");
        assertFalse(Main.replaceWebhook("  ", true));
        assertTrue(Main.replaceWebhook("https://otro.example/hook", true));
        var refused = assertThrows(IllegalArgumentException.class,
                () -> Main.replaceWebhook("https://otro.example/hook", false));
        assertTrue(refused.getMessage().contains("telegram.replace.webhook=true"));
    }

    /**
     * Las carpetas candidatas para el socket local: la del programa, la personal del usuario y la de su perfil
     * local, por ese orden (hay antivirus que bloquean los sockets en {@code AppData}).
     */
    @Test
    void listsSocketDirectoryCandidates() {
        Path install = Path.of("bot");
        assertEquals(List.of(install.resolve("data").resolve("tmp"), Path.of("C:/h", ".vistavial", "tmp"),
                Path.of("C:/u", "VistaVial", "tmp")), Main.socketCandidates(install, "C:/h", "C:/u"));
        assertEquals(List.of(Path.of("C:/u", "VistaVial", "tmp")), Main.socketCandidates(null, null, "C:/u"));
        assertEquals(List.of(install.resolve("data").resolve("tmp")), Main.socketCandidates(install, "", " "));
        assertEquals(List.of(), Main.socketCandidates(null, null, null));
    }

    /**
     * Se usa la primera candidata de ruta corta que se puede crear; si ninguna sirve, la del sistema.
     * Las rutas buenas son relativas (dentro de {@code target/}) para que la prueba no dependa de lo larga
     * que
     * sea la carpeta temporal del equipo.
     */
    @Test
    void choosesTheFirstUsableSocketDirectory() throws Exception {
        Path base = Files.createDirectories(Path.of("target", "sockets-" + ProcessHandle.current().pid()));
        Path tooLong = base.resolve("x".repeat(90));
        Path file = Files.writeString(base.resolve("fichero"), "");
        Path underAFile = file.resolve("tmp"); // No se puede crear una carpeta dentro de un fichero.
        Path good = base.resolve("tmp");
        assertTrue(good.toString().length() < 90, "Ruta de prueba demasiado larga: " + good);
        assertEquals(Optional.of(good), Main.socketDirectory(List.of(tooLong, underAFile, good)));
        assertTrue(Files.isDirectory(good), "La crea");
        assertFalse(Files.exists(tooLong));
        assertEquals(Optional.empty(), Main.socketDirectory(List.of(tooLong, underAFile)));
    }
}
