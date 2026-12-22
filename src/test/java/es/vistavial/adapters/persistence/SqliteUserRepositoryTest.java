/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

    /** Una alerta nueva nunca reutiliza el identificador de una borrada (cuyo envío de hoy ya consta). */
    @Test
    void neverReusesAlarmIds() throws Exception {
        try (var repo = open()) {
            repo.addAlarm(1, "07:40", "12345", List.of());
            long first = repo.alarms(1).getFirst().id();
            repo.removeAlarm(1, first);
            repo.addAlarm(1, "08:00", "12345", List.of());
            assertTrue(repo.alarms(1).getFirst().id() > first, "Identificador nuevo");
        }
    }

    /** Una base de datos de la versión 2 se migra conservando los datos y sin reutilizar identificadores. */
    @Test
    void migratesVersion2Databases() throws Exception {
        Path file = dir.resolve("data/test.db");
        java.nio.file.Files.createDirectories(file.getParent());
        try (var db = java.sql.DriverManager.getConnection("jdbc:sqlite:" + file);
                var s = db.createStatement()) {
            s.execute("create table users(id integer primary key, accepted integer not null default 0, radius integer,"
                    + " count integer, direction text not null default 'BOTH', language text,"
                    + " warnings integer not null default 0, visits integer not null default 0,"
                    + " plain integer not null default 0, created integer)");
            s.execute("create table alarms(id integer primary key, user integer not null, clock text not null,"
                    + " days text not null, favorites text not null)");
            s.execute("create table sent(user integer not null, k text not null,"
                    + " created integer not null default (unixepoch()), primary key(user, k))");
            s.execute("insert into users(id, accepted, radius, count, language) values(1, 1, 25, 5, 'es')");
            s.execute("insert into alarms values(3, 1, '07:40', '12345', '')");
            s.execute("insert into sent(user, k) values(1, 'alarm:9:2026-12-01')"); // Alerta 9, ya borrada.
            s.execute("pragma user_version=2");
        }
        try (var repo = open()) {
            assertEquals(1, repo.alarms(1).size(), "Se conservan las alertas");
            repo.addAlarm(1, "08:00", "12345", List.of());
            assertTrue(repo.alarms(1).stream().allMatch(a -> a.id() == 3 || a.id() > 9),
                    "Las nuevas no reutilizan ni el 3 ni el 9 del registro de envíos");
            repo.setBlocked(1, true);
            assertTrue(repo.alarms().isEmpty(), "La columna nueva funciona");
        }
    }

    /** Un bot antiguo no abre una base de datos de una versión más nueva (podría estropearla). */
    @Test
    void refusesDatabasesFromANewerVersion() throws Exception {
        open().close();
        try (var db = java.sql.DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("data/test.db"));
                var s = db.createStatement()) {
            s.execute("pragma user_version=99");
        }
        assertThrows(IllegalStateException.class, this::open);
    }

    /** Las alertas y avisos de quien bloqueó el bot se suspenden sin borrarse y se reanudan al desbloquear. */
    @Test
    void suspendsBlockedUsersWithoutDeletingTheirData() throws Exception {
        try (var repo = open()) {
            repo.update(1, Setting.ACCEPTED, true);
            repo.update(1, Setting.WARNINGS, true);
            repo.addAlarm(1, "07:40", "12345", List.of());
            repo.setBlocked(1, true);
            assertTrue(repo.alarms().isEmpty());
            assertTrue(repo.warningSubscribers().isEmpty());
            assertEquals(1, repo.alarms(1).size(), "Sus alertas se conservan");
        }
        try (var repo = open()) {
            assertTrue(repo.alarms().isEmpty(), "El bloqueo persiste tras reiniciar");
            repo.setBlocked(1, false);
            assertEquals(1, repo.alarms().size());
            assertEquals(List.of(1L), repo.warningSubscribers());
        }
    }

    /** Los grupos solo existen mientras tienen favoritos y borrar uno nunca borra sus favoritos. */
    @Test
    void groupsFavoritesWithoutLosingThem() throws Exception {
        try (var repo = open()) {
            long a = repo.addFavorite(1, "A", "a", "A6", 10, 10);
            long b = repo.addFavorite(1, "B", "b", "A6", 20, 20);
            long work = repo.addGroup(1, "Trabajo");
            assertEquals(work, repo.addGroup(1, "TRABAJO"), "Mismo grupo sin distinguir mayúsculas");
            assertTrue(repo.groups(1).isEmpty(), "Un grupo sin favoritos no se muestra");
            assertEquals(java.util.Optional.of(new es.vistavial.ports.UserRepository.Group(work, "Trabajo", 0)),
                    repo.group(1, work), "Pero existe: se le pueden añadir favoritos");
            assertTrue(repo.group(2, work).isEmpty(), "Solo lo ve su dueño");
            repo.setFavoriteGroup(1, a, work);
            repo.setFavoriteGroup(1, b, work);
            assertEquals(List.of(new es.vistavial.ports.UserRepository.Group(work, "Trabajo", 2)), repo.groups(1));
            assertTrue(repo.groups(2).isEmpty(), "Los grupos son de cada usuario");

            repo.removeFavorite(1, a);
            repo.setFavoriteGroup(1, b, 0);
            assertTrue(repo.groups(1).isEmpty(), "Al quedarse vacío, el grupo desaparece");

            long home = repo.addGroup(1, "Casa");
            repo.setFavoriteGroup(1, b, home);
            repo.removeGroup(1, home);
            assertEquals(0, repo.favorite(1, b).orElseThrow().group(), "Deshacer el grupo conserva el favorito");
        }
    }

    /**
     * Eliminar un grupo borra sus favoritos y los quita de las alertas, sin tocar los favoritos sin grupo ni
     * los grupos de otros usuarios.
     */
    @Test
    void deletesAGroupWithItsFavorites() throws Exception {
        try (var repo = open()) {
            long a = repo.addFavorite(1, "A", "a", "A6", 10, 10);
            long b = repo.addFavorite(1, "B", "b", "A6", 20, 20);
            long loose = repo.addFavorite(1, "C", "c", "A6", 30, 30);
            long work = repo.addGroup(1, "Trabajo");
            repo.setFavoriteGroup(1, a, work);
            repo.setFavoriteGroup(1, b, work);
            repo.addAlarm(1, "07:30", "12345", List.of(a, loose));
            repo.addAlarm(1, "18:00", "12345", List.of(b));
            long otherFavorite = repo.addFavorite(2, "A", "a", "A6", 10, 10);
            long otherGroup = repo.addGroup(2, "Trabajo");
            repo.setFavoriteGroup(2, otherFavorite, otherGroup);

            assertEquals(0, repo.deleteGroup(1, otherGroup), "El grupo de otro usuario no se toca");
            assertEquals(1, repo.groups(2).size());

            assertEquals(2, repo.deleteGroup(1, work));
            assertTrue(repo.groups(1).isEmpty());
            assertEquals(List.of(loose), repo.favorites(1).stream().map(f -> f.id()).toList(),
                    "Solo queda el favorito sin grupo");
            assertEquals(List.of(List.of(loose)), repo.alarms(1).stream().map(x -> x.favorites()).toList(),
                    "La alerta mixta conserva el resto; la que se queda vacía desaparece");
            assertEquals(1, repo.favorites(2).size(), "Los favoritos de otro usuario siguen");
        }
    }

    /**
     * Un favorito no se puede asignar al grupo de otro usuario; los nombres equivalentes (mayúsculas y
     * tildes) son el mismo grupo; y al abrir la base de datos se reparan las asociaciones incoherentes y los
     * grupos duplicados.
     */
    @Test
    void keepsGroupsConsistentAcrossUsersAndNames() throws Exception {
        long other;
        try (var repo = open()) {
            long mine = repo.addFavorite(1, "A", "a", "A6", 10, 10);
            other = repo.addGroup(2, "Trabajo");
            repo.setFavoriteGroup(2, repo.addFavorite(2, "B", "b", "A6", 20, 20), other);
            assertFalse(repo.setFavoriteGroup(1, mine, other), "Grupo de otro usuario: se rechaza");
            assertEquals(0, repo.favorite(1, mine).orElseThrow().group());
            assertEquals(1, repo.groups(2).getFirst().favorites(), "El recuento del otro usuario no cambia");
            assertEquals(new es.vistavial.ports.UserRepository.GroupSave(0, 0), repo.saveToGroup(1,
                    List.of(new es.vistavial.ports.UserRepository.NewFavorite("C", "c", "A6", 30)), other));

            long area = repo.addGroup(1, "ÁREA");
            assertEquals(area, repo.addGroup(1, "área"), "Mismo grupo sin distinguir mayúsculas ni tildes");
            var saved = repo.saveToGroup(1, List.of(new es.vistavial.ports.UserRepository.NewFavorite("A", "a", "A6", 10),
                    new es.vistavial.ports.UserRepository.NewFavorite("D", "d", "A6", 40)), area);
            assertEquals(new es.vistavial.ports.UserRepository.GroupSave(2, 0), saved, "Una ya era favorita sin grupo");
        }
        // Datos incoherentes de versiones anteriores, escritos directamente.
        try (var db = java.sql.DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("data/test.db"));
                var s = db.createStatement()) {
            s.execute("insert into fav_groups(user, name) values(1, 'Area')"); // Duplicado de «ÁREA».
            s.execute("update favorites set grp = " + other + " where user = 1 and camera = 'd'"); // Grupo ajeno.
        }
        try (var repo = open()) {
            assertEquals(1, repo.groups(1).size(), "Los duplicados se unen al abrir");
            assertEquals(0, repo.favorites(1).stream().filter(f -> f.camera().equals("d")).findFirst().orElseThrow()
                    .group(), "La asociación con un grupo ajeno se deshace");
            assertEquals(1, repo.groups(2).getFirst().favorites());
        }
    }

    /** Las entregas pendientes se guardan junto con el último minuto revisado y se pueden retirar. */
    @Test
    void storesPendingAlarmsTogetherWithTheCursor() throws Exception {
        try (var repo = open()) {
            repo.addPendingAlarms(List.of(new es.vistavial.ports.UserRepository.PendingAlarm(1, "alarm:1:d", 1, 100)),
                    "cursor", "07:40");
        }
        try (var repo = open()) {
            assertEquals("07:40", repo.state("cursor").orElseThrow());
            assertEquals(1, repo.pendingAlarms().size(), "Sobrevive a un reinicio");
            repo.removePendingAlarm(1, "alarm:1:d");
            assertTrue(repo.pendingAlarms().isEmpty());
        }
    }

    /** Los datos internos del bot se guardan y sobreviven a un reinicio. */
    @Test
    void storesInternalState() throws Exception {
        try (var repo = open()) {
            assertTrue(repo.state("x").isEmpty());
            repo.saveState("x", "1");
            repo.saveState("x", "2");
        }
        try (var repo = open()) {
            assertEquals("2", repo.state("x").orElseThrow());
        }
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

    /**
     * En una sola consulta: los favoritos de todos los suscritos a los avisos (no los de quien no lo está) y
     * los avisos enviados a un usuario que empiezan por un prefijo.
     */
    @Test
    void loadsWarningDataInBulk() throws Exception {
        try (var repo = open()) {
            for (long user : List.of(1L, 2L, 3L)) {
                repo.update(user, Setting.ACCEPTED, true);
                repo.addFavorite(user, "A" + user, "a", "A6", 10, 10);
            }
            repo.addFavorite(1, "B", "b", "M30", 3, 3);
            repo.update(1, Setting.WARNINGS, true);
            repo.update(2, Setting.WARNINGS, true);
            repo.setBlocked(2, true);
            var favorites = repo.warningFavorites();
            assertEquals(java.util.Set.of(1L), favorites.keySet(), "Ni el que bloqueó el bot ni el no suscrito");
            assertEquals(List.of("A1", "B"), favorites.get(1L).stream().map(f -> f.label()).toList());

            repo.markSent(1, "event:i1:2");
            repo.markSent(1, "event:i2");
            repo.markSent(1, "eventual");
            repo.markSent(1, "alarm:5:2026-12-04");
            repo.markSent(2, "event:i3:1");
            assertEquals(java.util.Set.of("event:i1:2", "event:i2"), repo.sentKeys(1, "event:"));
            assertEquals(5, repo.sentKeys(1, "").size() + repo.sentKeys(2, "").size());
        }
    }

    /**
     * Crear grupos sin parar no llena la base de datos: los vacíos se borran; los que tienen favoritos,
     * nunca.
     */
    @Test
    void doesNotAccumulateEmptyGroups() throws Exception {
        try (var repo = open()) {
            long work = repo.addGroup(1, "Trabajo");
            repo.setFavoriteGroup(1, repo.addFavorite(1, "A", "a", "A6", 10, 10), work);
            for (int i = 0; i < 3 * SqliteUserRepository.MAX_GROUPS; i++) {
                repo.addGroup(1, "Grupo " + i);
            }
            assertTrue(repo.groups(1).size() <= SqliteUserRepository.MAX_GROUPS);
            assertTrue(repo.group(1, work).isPresent());
        }
    }
}
