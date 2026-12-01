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
import es.vistavial.ports.MessageGateway;
import es.vistavial.ports.UserRepository.Setting;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Pruebas de las alertas programadas ante errores de entrega. */
class AlertSchedulerTest {

    private static final long USER = 7;

    @TempDir
    Path dir;

    private static final ZonedDateTime MONDAY = ZonedDateTime.parse("2026-11-30T07:38:00+01:00[Europe/Madrid]");

    /** Telegram simulado que falla las primeras {@code failures} llamadas de envío con el código indicado. */
    private static final class FlakyGateway implements MessageGateway {
        final RecordingGateway recorded = new RecordingGateway();
        int failures;
        int code = 500;

        @Override
        public JsonNode call(String method, Map<String, Object> fields, Map<String, byte[]> uploads) throws Exception {
            if (method.startsWith("send") && !method.equals("sendChatAction") && failures > 0) {
                failures--;
                throw new TelegramException(code, "fallo simulado");
            }
            return recorded.call(method, fields, uploads);
        }
    }

    private final FlakyGateway api = new FlakyGateway();
    private final AtomicReference<Instant> now = new AtomicReference<>(MONDAY.toInstant());

    /** Repositorio con un usuario que tiene una alerta a las 07:40 de lunes a viernes con una cámara favorita. */
    private SqliteUserRepository repository() throws Exception {
        var users = new SqliteUserRepository(dir.resolve("bot.db"), 25, 5, "es");
        if (users.alarms(USER).isEmpty()) {
            users.update(USER, Setting.ACCEPTED, true);
            long favorite = users.addFavorite(USER, "A-6", "a", "A6", 10, 10);
            users.addAlarm(USER, "07:40", "12345", List.of(favorite));
        }
        return users;
    }

    private FakeTraffic traffic() {
        return new FakeTraffic(List.of(camera("a", 10, Direction.UP)), List.of(), now.get());
    }

    /** Número de alertas «Mi trayecto» entregadas. */
    private long delivered() {
        return api.recorded.calls.stream().filter(c -> c.text().contains("Mi trayecto · 07:40")).count();
    }

    /** Si un usuario bloqueó el bot, sus alertas y avisos se suspenden sin borrarse y se reanudan si vuelve. */
    @Test
    void suspendsAlertsOfUsersWhoBlockedTheBot() throws Exception {
        api.failures = Integer.MAX_VALUE;
        api.code = 403;
        var traffic = traffic();
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            users.update(USER, Setting.WARNINGS, true);
            alerts.tick(MONDAY);
            alerts.tick(MONDAY.plusMinutes(2));
            assertTrue(users.alarms().isEmpty(), "No se le envían alertas");
            assertTrue(users.warningSubscribers().isEmpty(), "Ni avisos");
            assertEquals(1, users.alarms(USER).size(), "Pero sus alertas se conservan");
            assertTrue(users.preferences(USER).warnings(), "Y sus ajustes");
            users.setBlocked(USER, false); // Vuelve a escribir al bot.
            assertEquals(1, users.alarms().size());
        }
    }

    /** Un envío fallido no se da por hecho: se reintenta y, cuando sale, se registra una sola vez. */
    @Test
    void retriesFailedDeliveriesAndRecordsThemOnlyAfterSuccess() throws Exception {
        api.failures = 1;
        var traffic = traffic();
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            alerts.tick(MONDAY);
            alerts.tick(MONDAY.plusMinutes(2)); // 07:40: el envío falla.
            assertEquals(0, delivered());
            assertFalse(users.wasSent(USER, "alarm:" + users.alarms(USER).getFirst().id() + ":2026-11-30"),
                    "No se registra un envío que no salió");
            alerts.tick(MONDAY.plusMinutes(2).plusSeconds(15)); // Reintento.
            assertEquals(1, delivered());
            alerts.tick(MONDAY.plusMinutes(3));
            alerts.tick(MONDAY.plusMinutes(4));
            assertEquals(1, delivered(), "Una vez entregada no se repite");
        }
    }

    /** Las alertas de los minutos en que el bot estuvo parado se recuperan al volver a arrancarlo. */
    @Test
    void recoversAlertsMissedWhileTheBotWasStopped() throws Exception {
        var traffic = traffic();
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            alerts.tick(MONDAY); // 07:38: el bot se detiene después.
        }
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            alerts.tick(MONDAY.plusMinutes(5)); // 07:43, tras reiniciar.
            assertEquals(1, delivered(), "Se recupera la alerta de las 07:40");
        }
    }
}
