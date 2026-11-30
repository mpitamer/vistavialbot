/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import es.vistavial.domain.Direction;
import es.vistavial.ports.UserRepository.Setting;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Pruebas del repositorio SQLite sobre un fichero temporal. */
class SqliteUserRepositoryTest {

    @TempDir
    Path dir;

    /** Abre el repositorio de prueba. */
    private SqliteUserRepository open() throws Exception {
        return new SqliteUserRepository(dir.resolve("data/test.db"), 25, 5, "es");
    }

    /** Los usuarios nuevos reciben los valores por defecto y sus ajustes se guardan. */
    @Test
    void createsUsersWithDefaultsAndUpdatesSettings() throws Exception {
        try (var repo = open()) {
            var prefs = repo.preferences(1);
            assertFalse(prefs.accepted());
            assertEquals(25, prefs.radiusKm());
            assertEquals(Direction.BOTH, prefs.direction());
            repo.update(1, Setting.ACCEPTED, true);
            repo.update(1, Setting.DIRECTION, Direction.DOWN);
            repo.update(1, Setting.PLAIN_TEXT, true);
            repo.update(1, Setting.RADIUS, 50);
            prefs = repo.preferences(1);
            assertTrue(prefs.accepted());
            assertTrue(prefs.plainText());
            assertEquals(Direction.DOWN, prefs.direction());
            assertEquals(50, prefs.radiusKm());
        }
    }

    /** Favoritos y alertas sobreviven a un reinicio; al borrar un favorito se limpian sus alertas. */
    @Test
    void persistsFavoritesAndAlarmsAcrossRestarts() throws Exception {
        long camera;
        long segment;
        try (var repo = open()) {
            camera = repo.addFavorite(7, "A-6 · PK 20", "cam1", "A6", 20, 20);
            assertEquals(camera, repo.addFavorite(7, "duplicado", "cam1", "A6", 20, 20), "Sin duplicados");
            segment = repo.addFavorite(7, "A-6 · PK 0–50", "", "A6", 0, 50);
            repo.renameFavorite(7, camera, "Salida de casa");
            repo.addAlarm(7, "07:40", "12345", List.of(camera, segment));
            repo.markSent(7, "event:1");
        }
        try (var repo = open()) {
            var favorites = repo.favorites(7);
            assertEquals(2, favorites.size());
            assertEquals("Salida de casa", favorites.getFirst().label());
            assertTrue(favorites.get(1).isSegment());
            assertEquals(List.of(camera, segment), repo.alarms(7).getFirst().favorites());
            assertTrue(repo.wasSent(7, "event:1"));
            assertFalse(repo.wasSent(8, "event:1"));

            repo.removeFavorite(7, camera);
            assertEquals(List.of(segment), repo.alarms(7).getFirst().favorites(), "Se retira de las alertas");
            repo.removeFavorite(7, segment);
            assertTrue(repo.alarms(7).isEmpty(), "Una alerta sin favoritos se elimina");
            assertTrue(repo.favorite(7, segment).isEmpty());
        }
    }

    /** Lista los usuarios suscritos a los avisos y calcula los totales de administración. */
    @Test
    void listsWarningSubscribersAndTotals() throws Exception {
        try (var repo = open()) {
            repo.update(1, Setting.ACCEPTED, true);
            repo.update(1, Setting.WARNINGS, true);
            repo.update(2, Setting.WARNINGS, true); // no ha aceptado el aviso de uso
            repo.recordVisit(1);
            repo.recordVisit(1);
            assertEquals(List.of(1L), repo.warningSubscribers());
            long[] totals = repo.totals();
            assertEquals(2, totals[0]);
            assertEquals(2, totals[1]);
        }
    }
}
