/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Copias de seguridad diarias de la base de datos de usuarios. */
class DatabaseBackupsTest {

    @TempDir
    Path dir;

    /** Copias de la carpeta, por nombre. */
    private Stream<String> copies(Path backups) throws Exception {
        try (Stream<Path> files = Files.list(backups)) {
            return files.map(p -> p.getFileName().toString()).sorted().toList().stream();
        }
    }

    /**
     * Una copia al día con todos los datos (también los que aún están en el WAL), ninguna más el mismo día, y
     * solo se conservan las más recientes; los demás ficheros de la carpeta no se tocan.
     */
    @Test
    void keepsOneCopyPerDayAndRotatesThem() throws Exception {
        var now = new AtomicReference<>(Instant.parse("2026-12-04T09:00:00Z"));
        Path backups = dir.resolve("backups");
        try (var users = new SqliteUserRepository(dir.resolve("bot.db"), 25, 5, "es");
                var copies = new DatabaseBackups(users, backups, 3, now::get)) {
            users.addFavorite(7, "A-6", "a", "A6", 10, 10);
            Path first = copies.backupIfDue();
            assertNotNull(first);
            assertEquals("vistavial-2026-12-04.db", first.getFileName().toString());
            assertNull(copies.backupIfDue(), "Ya hay copia de hoy");
            try (var restored = new SqliteUserRepository(first, 25, 5, "es")) {
                assertEquals("A-6", restored.favorites(7).getFirst().label(), "La copia tiene los datos");
            }

            Files.writeString(backups.resolve("notas.txt"), "no es una copia");
            for (int day = 1; day <= 4; day++) {
                now.set(now.get().plus(Duration.ofDays(1)));
                assertNotNull(copies.backupIfDue());
            }
            assertEquals(java.util.List.of("notas.txt", "vistavial-2026-12-06.db", "vistavial-2026-12-07.db",
                    "vistavial-2026-12-08.db"), copies(backups).toList());
            assertTrue(copies(backups).noneMatch(n -> n.endsWith(".tmp")), "Ninguna copia a medias");
        }
    }

    /**
     * Un fichero vacío, o una base SQLite que no es del bot, con el nombre de la copia de hoy no cuenta como
     * copia: se aparta y se rehace, y la copia buena anterior solo se borra cuando ya hay una válida de hoy.
     */
    @Test
    void replacesAnInvalidCopyOfTodayBeforeRotating() throws Exception {
        var now = new AtomicReference<>(Instant.parse("2026-12-04T09:00:00Z"));
        Path backups = dir.resolve("backups");
        try (var users = new SqliteUserRepository(dir.resolve("bot.db"), 25, 5, "es");
                var copies = new DatabaseBackups(users, backups, 1, now::get)) {
            users.addFavorite(7, "A-6", "a", "A6", 10, 10);
            Path first = copies.backupIfDue();
            assertTrue(DatabaseBackups.valid(first));

            now.set(now.get().plus(Duration.ofDays(1)));
            Path today = backups.resolve("vistavial-2026-12-05.db");
            Files.createFile(today); // Vacío.
            assertFalse(DatabaseBackups.valid(today));
            assertEquals(today, copies.backupIfDue(), "Se rehace");
            assertTrue(DatabaseBackups.valid(today));
            assertEquals(java.util.List.of("vistavial-2026-12-05.db", "vistavial-2026-12-05.db.invalid"),
                    copies(backups).toList(), "La anterior se borra solo ahora que la de hoy es válida");

            now.set(now.get().plus(Duration.ofDays(1)));
            Path foreign = backups.resolve("vistavial-2026-12-06.db");
            try (var db = java.sql.DriverManager.getConnection("jdbc:sqlite:" + foreign);
                    var s = db.createStatement()) {
                s.execute("create table otra(x integer)");
            }
            assertFalse(DatabaseBackups.valid(foreign), "SQLite válida, pero no del bot");
            assertEquals(foreign, copies.backupIfDue());
            try (var restored = new SqliteUserRepository(foreign, 25, 5, "es")) {
                assertEquals("A-6", restored.favorites(7).getFirst().label());
            }
        }
    }

    /**
     * No cuentan como copia un fichero que no existe, uno con contenido que no es SQLite ni una base del bot
     * con las páginas dañadas, aunque conserve la cabecera.
     */
    @Test
    void rejectsFilesThatAreNotIntactDatabases() throws Exception {
        assertFalse(DatabaseBackups.valid(dir.resolve("no-existe.db")), "No existe");

        Path text = dir.resolve("texto.db");
        Files.writeString(text, "no es una base de datos ".repeat(100));
        assertFalse(DatabaseBackups.valid(text), "Sin cabecera SQLite");

        Path backups = dir.resolve("backups");
        Path good;
        try (var users = new SqliteUserRepository(dir.resolve("bot.db"), 25, 5, "es");
                var copies = new DatabaseBackups(users, backups, 3, () -> Instant.parse("2026-12-04T09:00:00Z"))) {
            users.addFavorite(7, "A-6", "a", "A6", 10, 10);
            good = copies.backupIfDue();
        }
        byte[] bytes = Files.readAllBytes(good);
        for (int page : new int[] {0, 1}) {
            byte[] damaged = bytes.clone();
            // Se respeta la cabecera de 100 bytes del fichero y se estropea el resto de la página.
            int from = page == 0 ? 100 : 4096;
            java.util.Arrays.fill(damaged, from, Math.min(damaged.length, from + 4096 - (page == 0 ? 100 : 0)),
                    (byte) 0x5A);
            Path copy = dir.resolve("dañada-" + page + ".db");
            Files.write(copy, damaged);
            assertFalse(DatabaseBackups.valid(copy), "Página " + page + " dañada");
        }
    }
}
