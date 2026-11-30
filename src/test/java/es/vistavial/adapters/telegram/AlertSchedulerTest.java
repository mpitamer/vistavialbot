/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import static es.vistavial.TestData.camera;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import es.vistavial.adapters.persistence.SqliteUserRepository;
import es.vistavial.adapters.telegram.TelegramClient.TelegramException;
import es.vistavial.domain.Direction;
import es.vistavial.ports.UserRepository.Setting;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Pruebas de las alertas programadas ante errores de entrega. */
class AlertSchedulerTest {

    private static final long USER = 7;

    @TempDir
    Path dir;

    /** Si un usuario bloqueó el bot, sus alertas se eliminan y sus avisos se desactivan. */
    @Test
    void forgetsAlertsOfUsersWhoBlockedTheBot() throws Exception {
        var monday = ZonedDateTime.parse("2026-11-30T07:40:00+01:00[Europe/Madrid]");
        Instant now = monday.toInstant();
        var traffic = new FakeTraffic(List.of(camera("a", 10, Direction.UP)), List.of(), now);
        // Telegram responde 403 a cualquier envío: el usuario ha bloqueado el bot.
        var blocked = new es.vistavial.ports.MessageGateway() {
            @Override
            public JsonNode call(String method, Map<String, Object> fields, Map<String, byte[]> uploads)
                    throws Exception {
                throw new TelegramException(403, "Forbidden: bot was blocked by the user");
            }
        };
        try (var users = new SqliteUserRepository(dir.resolve("bot.db"), 25, 5, "es");
                var bot = new BotController(new Messenger(blocked), traffic, users, traffic, Set.of(), () -> now);
                var alerts = new AlertScheduler(users, traffic, bot, () -> now, (user, task) -> task.run())) {
            users.update(USER, Setting.ACCEPTED, true);
            users.update(USER, Setting.WARNINGS, true);
            long favorite = users.addFavorite(USER, "A-6", "a", "A6", 10, 10);
            users.addAlarm(USER, "07:40", "12345", List.of(favorite));

            alerts.tick(monday.minusMinutes(1));
            alerts.tick(monday);

            assertTrue(users.alarms(USER).isEmpty(), "Se eliminan sus alertas");
            assertFalse(users.preferences(USER).warnings(), "Se desactivan sus avisos");
            assertEquals(1, users.favorites(USER).size(), "Sus favoritos se conservan por si vuelve");
        }
    }
}
