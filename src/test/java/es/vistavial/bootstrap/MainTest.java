/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** Pruebas del arranque que no tocan Telegram ni el sistema. */
class MainTest {

    /** Ejecutado desde {@code target/classes}, la carpeta de instalación es la raíz del proyecto, no {@code target}. */
    @Test
    void installDirIsTheProjectRootWhenRunFromTarget() throws Exception {
        Path dir = Main.installDir();
        assertTrue(dir.isAbsolute(), dir.toString());
        assertTrue(Files.isRegularFile(dir.resolve("pom.xml")), "Raíz del proyecto: " + dir);
        assertEquals(Path.of("").toAbsolutePath(), dir, "Maven ejecuta las pruebas desde la raíz del proyecto");
    }
}
