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
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Registro de consultas en un fichero de texto. */
class ActivityFileTest {

    @TempDir
    Path dir;

    /** Cabecera y una línea por consulta, en columnas alineadas; los textos largos se recortan. */
    @Test
    void writesAlignedColumns() throws Exception {
        Path file = dir.resolve("data").resolve("consultas.txt");
        var log = new ActivityFile(file, ZoneId.of("Europe/Madrid"));
        log.record(Instant.parse("2026-12-08T17:30:05Z"), 123456789, "fulano", "Cámara A-6 PK 20,0");
        log.record(Instant.parse("2026-12-08T17:31:00Z"), 42, "", "«" + "x".repeat(200) + "»");
        var lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        assertEquals(4, lines.size(), String.join("\n", lines));
        assertEquals("Fecha y hora         Usuario       Alias                     Consulta", lines.get(0));
        assertTrue(lines.get(1).matches("-+"), lines.get(1));
        assertEquals("2026-12-08 18:30:05  123456789     @fulano                   Cámara A-6 PK 20,0", lines.get(2));
        assertTrue(lines.get(3).startsWith("2026-12-08 18:31:00  42            —                         «xxx"));
        assertTrue(lines.get(3).endsWith("…") && lines.get(3).length() == 61 + 80, "Recortada a 80: " + lines.get(3));
    }

    /** El fichero solo es accesible para su propietario: lleva identificadores y nombres de usuario. */
    @Test
    void isReadableOnlyByItsOwner() throws Exception {
        Path file = dir.resolve("consultas.txt");
        new ActivityFile(file, ZoneId.of("UTC")).record(Instant.EPOCH, 1, "a", "Menú");
        var acl = Files.getFileAttributeView(file, AclFileAttributeView.class);
        if (acl != null) {
            var entries = acl.getAcl();
            assertEquals(1, entries.size(), entries.toString());
            assertEquals(acl.getOwner(), entries.getFirst().principal());
        } else {
            var posix = Files.getFileAttributeView(file, PosixFileAttributeView.class);
            assertEquals("rw-------", PosixFilePermissions.toString(posix.readAttributes().permissions()));
        }
    }

    /**
     * Un fichero que ya existía con permisos más abiertos (copiado de otro equipo, o creado cuando no se
     * pudieron
     * ajustar) se protege antes de añadirle ninguna consulta.
     */
    @Test
    void protectsAnExistingFileBeforeWritingToIt() throws Exception {
        Path file = Files.writeString(dir.resolve("consultas.txt"), "previo\n");
        var posix = Files.getFileAttributeView(file, PosixFileAttributeView.class);
        if (posix != null) {
            posix.setPermissions(PosixFilePermissions.fromString("rw-r--r--"));
        } else {
            var acl = Files.getFileAttributeView(file, AclFileAttributeView.class);
            var open = new java.util.ArrayList<>(acl.getAcl());
            open.add(java.nio.file.attribute.AclEntry.newBuilder(open.getFirst())
                    .setPermissions(java.nio.file.attribute.AclEntryPermission.READ_DATA).build());
            acl.setAcl(open);
            assertTrue(acl.getAcl().size() > 1, "El fichero de partida no está protegido");
        }
        new ActivityFile(file, ZoneId.of("UTC")).record(Instant.EPOCH, 1, "a", "Menú");
        assertTrue(ActivityFile.isOwnerOnly(file));
        assertEquals(2, Files.readAllLines(file).size());
    }

    /** Si no se puede garantizar que solo lo lea el propietario, no se escribe ninguna consulta. */
    @Test
    void writesNothingWhenTheFileCannotBeProtected() throws Exception {
        Path file = dir.resolve("consultas.txt");
        var log = new ActivityFile(file, ZoneId.of("UTC"), f -> false);
        log.record(Instant.EPOCH, 1, "fulano", "Menú");
        log.record(Instant.EPOCH, 2, "mengano", "Menú");
        String text = Files.exists(file) ? Files.readString(file) : "";
        assertFalse(text.contains("fulano") || text.contains("mengano"), text);
    }

    /** Si no se puede escribir, la consulta se atiende igual: el registro no lanza excepciones. */
    @Test
    void neverFailsTheRequest() throws Exception {
        Path notADirectory = Files.writeString(dir.resolve("fichero"), "");
        var log = new ActivityFile(notADirectory.resolve("consultas.txt"), ZoneId.of("UTC"));
        log.record(Instant.EPOCH, 1, "a", "Menú");
        log.record(Instant.EPOCH, 1, "a", "Menú");
    }

    /**
     * Al llegar al tamaño máximo se empieza otro fichero y se conserva solo el anterior, también protegido.
     */
    @Test
    void startsANewFileWhenItGrowsTooMuch() throws Exception {
        Path file = dir.resolve("consultas.txt");
        Path previous = dir.resolve("consultas.anterior.txt");
        var log = new ActivityFile(file, ZoneId.of("UTC"));
        for (String content : new String[] {"a", "b"}) {
            Files.writeString(file, content.repeat((int) ActivityFile.MAX_BYTES));
            log.record(Instant.EPOCH, 1, "a", "Menú\u0007\nfalsa línea");
            assertEquals(3, Files.readAllLines(file).size(), "Cabecera y una sola línea");
            assertTrue(Files.readString(previous).startsWith(content), "El anterior es el último que se llenó");
            assertEquals(ActivityFile.MAX_BYTES, Files.size(previous));
        }
        log.record(Instant.EPOCH, 1, "a", "Menú");
        assertEquals(4, Files.readAllLines(file).size(), "Y sigue en el mismo");
        assertTrue(ActivityFile.isOwnerOnly(file));
    }
}
