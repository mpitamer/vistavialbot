/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AccessListsTest {

    @TempDir
    Path dir;

    /**
     * Escribe una lista con la fecha de modificación indicada.
     * Así se nota el cambio aunque ocurra en el mismo segundo.
     */
    private void write(String name, String content, long second) throws Exception {
        Path file = dir.resolve(name);
        Files.writeString(file, content, StandardCharsets.UTF_8);
        Files.setLastModifiedTime(file, FileTime.from(Instant.ofEpochSecond(second)));
    }

    private AccessLists lists() {
        return new AccessLists(dir.resolve("blacklist.txt"), dir.resolve("whitelist.txt"));
    }

    /** Si faltan, se crean con su ejemplo comentado, y así el bot sigue abierto a todos. */
    @Test
    void createsBothFilesWithACommentedExampleAndLetsEveryoneIn() throws Exception {
        var lists = lists();
        assertTrue(lists.allows(123456789L), "El ejemplo está comentado: no cuenta");
        String black = Files.readString(dir.resolve("blacklist.txt"));
        String white = Files.readString(dir.resolve("whitelist.txt"));
        assertTrue(black.contains("# 123456789"), black);
        assertTrue(white.contains("# 123456789"), white);
        assertTrue(black.lines().allMatch(l -> l.startsWith("#")), "Ningún identificador por defecto");
        assertTrue(white.lines().allMatch(l -> l.startsWith("#")), "Ningún identificador por defecto");
    }

    /** No se sobrescribe una lista que ya existe. */
    @Test
    void keepsExistingLists() throws Exception {
        write("blacklist.txt", "42\n", 1000);
        var lists = lists();
        assertEquals("42\n", Files.readString(dir.resolve("blacklist.txt")));
        assertFalse(lists.allows(42));
    }

    /** La lista negra excluye; con lista blanca, solo entran los de la lista; la negra manda. */
    @Test
    void blacklistBansAndWhitelistRestricts() throws Exception {
        write("blacklist.txt", "7   # por uso indebido\n", 1000);
        write("whitelist.txt", "# mis cuentas\n5\n  6  \n7\nno-es-un-id\n", 1000);
        var lists = lists();
        assertTrue(lists.allows(5));
        assertTrue(lists.allows(6), "Se ignoran los espacios");
        assertFalse(lists.allows(7), "La lista negra tiene prioridad");
        assertFalse(lists.allows(8), "No está en la lista blanca");
    }

    /**
     * Algunos editores de Windows guardan una marca invisible (BOM) al principio del fichero.
     * El primer identificador cuenta igual: si se perdiera, la lista blanca quedaría vacía y dejaría entrar a
     * todos.
     */
    @Test
    void readsTheFirstIdentifierAfterAByteOrderMark() throws Exception {
        write("whitelist.txt", "\uFEFF42\n", 1000);
        write("blacklist.txt", "\uFEFF7\n", 1000);
        var lists = lists();
        assertTrue(lists.allows(42));
        assertFalse(lists.allows(99), "Solo entran los de la lista blanca");
        assertFalse(lists.allows(7), "El primer vetado también cuenta");
    }

    /**
     * Una lista blanca con líneas pero ningún identificador válido (por ejemplo, «@alias») no abre el bot a
     * todos:
     * se escribió para restringirlo, así que no entra nadie hasta que se corrija.
     */
    @Test
    void aWhitelistWithOnlyInvalidLinesLetsNobodyIn() throws Exception {
        write("whitelist.txt", "@alias\n", 1000);
        assertFalse(lists().allows(42));
    }

    /** Los cambios se aplican sin reiniciar el bot, y una lista borrada deja de contar. */
    @Test
    void readsTheListsAgainWhenTheyChange() throws Exception {
        var lists = lists();
        assertTrue(lists.allows(9));
        write("blacklist.txt", "9\n", 2000);
        assertFalse(lists.allows(9));
        write("blacklist.txt", "# 9\n", 3000);
        assertTrue(lists.allows(9));
        write("whitelist.txt", "1\n", 4000);
        assertFalse(lists.allows(9));
        Files.delete(dir.resolve("whitelist.txt"));
        assertTrue(lists.allows(9));
    }
}
