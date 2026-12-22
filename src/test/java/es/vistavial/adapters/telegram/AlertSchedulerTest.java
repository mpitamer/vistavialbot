/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import static es.vistavial.TestData.camera;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import es.vistavial.adapters.persistence.SqliteUserRepository;
import es.vistavial.adapters.telegram.TelegramClient.TelegramException;
import es.vistavial.domain.Direction;
import es.vistavial.domain.IncidentType;
import es.vistavial.ports.MessageGateway;
import es.vistavial.ports.UserRepository;
import es.vistavial.ports.UserRepository.Setting;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
        /** Método que falla ({@code null}: cualquier envío). */
        String failMethod;
        /** Llamadas de ese método que se dejan pasar antes de empezar a fallar. */
        int skip;

        @Override
        public JsonNode call(String method, Map<String, Object> fields, Map<String, byte[]> uploads) throws Exception {
            boolean target = failMethod == null ? method.startsWith("send") && !method.equals("sendChatAction")
                    : method.equals(failMethod);
            if (target && skip > 0) {
                skip--;
            } else if (target && failures > 0) {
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

    /** Fuentes simuladas con una cámara en la A-6 y sin incidencias. */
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

    /**
     * Un aviso por incidencia y nivel: si un accidente ya avisado se convierte en corte, se vuelve a avisar
     * señalando que ha empeorado; más de cuatro a la vez se resumen y se dan todas por avisadas.
     */
    @Test
    void warnsAgainWhenAnIncidentGetsWorseAndGroupsTheRest() throws Exception {
        var traffic = traffic();
        var p = camera("a", 10, Direction.UP).point();
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            users.addFavorite(USER, "A-6 · PK 0–50", "", "A6", 0, 50);
            users.update(USER, Setting.WARNINGS, true);
            traffic.incidents = List.of(es.vistavial.TestData.incident("acc", "A-6", 10, 10, IncidentType.ACCIDENT, p));
            traffic.updated = now.get();
            alerts.tick(MONDAY);
            assertEquals(1, warnings(), "Accidente avisado");

            traffic.incidents = List.of(es.vistavial.TestData.incident("acc", "A-6", 10, 10, IncidentType.CLOSURE, p));
            traffic.updated = now.get().plusSeconds(180); // Parte nuevo: el mismo incidente es ahora un corte.
            alerts.tick(MONDAY.plusMinutes(3));
            assertEquals(2, warnings(), "Vuelve a avisar porque ha empeorado");
            assertTrue(lastWarning().contains("Ha empeorado"));

            var many = new java.util.ArrayList<es.vistavial.domain.Incident>();
            for (int i = 0; i < 6; i++) {
                many.add(es.vistavial.TestData.incident("c" + i, "A-6", 20 + i, 21 + i, IncidentType.CLOSURE, p));
            }
            traffic.incidents = many;
            traffic.updated = now.get().plusSeconds(360);
            alerts.tick(MONDAY.plusMinutes(6));
            assertEquals(3, warnings());
            assertTrue(lastWarning().contains("… y 2 más"), "Las que no caben se resumen");
            traffic.updated = now.get().plusSeconds(540);
            alerts.tick(MONDAY.plusMinutes(9));
            assertEquals(3, warnings(), "Las resumidas también constan como avisadas");
        }
    }

    /**
     * Un corte nuevo del Gobierno Vasco se avisa aunque el parte de la DGT no haya cambiado (ni sea
     * reciente), y una sola vez; una incidencia de la DGT con su parte caducado no se avisa.
     */
    @Test
    void warnsAboutRegionalIncidentsWithoutANewDgtReport() throws Exception {
        var traffic = traffic();
        var p = camera("a", 10, Direction.UP).point();
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            users.addFavorite(USER, "A-6 · PK 0–50", "", "A6", 0, 50);
            users.update(USER, Setting.WARNINGS, true);
            var dgt = es.vistavial.TestData.incident("dgt", "A-6", 30, 30, IncidentType.CLOSURE, p);
            traffic.updated = now.get().minusSeconds(3600); // El parte de la DGT lleva una hora sin actualizarse.
            traffic.incidents = List.of(dgt);
            traffic.revision = 1;
            alerts.tick(MONDAY);
            assertEquals(0, warnings(), "Con el parte de la DGT caducado no se avisa de sus incidencias");

            var basque = new es.vistavial.domain.Incident("eus", "A-6", 12, 12, Direction.UNKNOWN, p, "", "",
                    IncidentType.CLOSURE, List.of("roadClosed"), es.vistavial.domain.Severity.UNKNOWN, null, null, "",
                    "Gobierno Vasco");
            traffic.incidents = List.of(dgt, basque);
            traffic.revision = 2; // Solo ha cambiado la fuente vasca.
            alerts.tick(MONDAY.plusMinutes(1));
            assertEquals(1, warnings(), "El corte vasco se avisa sin esperar a la DGT");
            assertFalse(lastWarning().contains("PK 30"), "Pero no el de la DGT caducada");

            traffic.revision = 3;
            alerts.tick(MONDAY.plusMinutes(2));
            assertEquals(1, warnings(), "Cada incidencia se avisa una sola vez");
        }
    }

    /**
     * Secuencia DGT caducada → parte autonómico vigente con la misma incidencia → la DGT se recupera: el
     * corte se avisa con la versión autonómica (la de la DGT, que lo ocultaba en el parte, está caducada) y
     * una sola vez.
     */
    @Test
    void warnsOnceAboutAnIncidentPublishedByBothSources() throws Exception {
        var traffic = traffic();
        var p = camera("a", 10, Direction.UP).point();
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            users.addFavorite(USER, "A-6 · PK 0–50", "", "A6", 0, 50);
            users.update(USER, Setting.WARNINGS, true);
            var dgt = es.vistavial.TestData.incident("dgt", "A-6", 12, 12, IncidentType.CLOSURE, p);
            var basque = new es.vistavial.domain.Incident("eus", "A-6", 12, 12, Direction.UNKNOWN, p, "", "",
                    IncidentType.CLOSURE, List.of("roadClosed"), es.vistavial.domain.Severity.UNKNOWN, null, null, "",
                    "Gobierno Vasco");
            traffic.updated = now.get().minusSeconds(7200); // La DGT lleva dos horas sin actualizarse.
            traffic.incidents = List.of(dgt);
            traffic.revision = 1;
            alerts.tick(MONDAY);
            assertEquals(0, warnings(), "Solo la DGT caducada: no se avisa");

            traffic.regional = List.of(basque); // Llega la misma incidencia de la fuente vasca: el parte no cambia.
            traffic.twins = Map.of("dgt", Set.of("eus"), "eus", Set.of("dgt"));
            traffic.revision = 2;
            alerts.tick(MONDAY.plusMinutes(1));
            assertEquals(1, warnings(), "Se avisa con la versión vasca, vigente");

            traffic.updated = now.get(); // La DGT se recupera: su versión vuelve a ser la del parte.
            traffic.revision = 3;
            alerts.tick(MONDAY.plusMinutes(2));
            assertEquals(1, warnings(), "No se repite con el identificador de la DGT");

            traffic.twins = Map.of(); // Aunque la fuente vasca deje de publicarla.
            traffic.regional = List.of();
            traffic.revision = 4;
            alerts.tick(MONDAY.plusMinutes(3));
            assertEquals(1, warnings(), "Ya constaba como avisada también con el identificador de la DGT");
        }
    }

    /**
     * El resumen de una alerta juzga los datos de todas las zonas del trayecto: con la DGT al día pero la
     * fuente vasca sin actualizar, un trayecto por Gipuzkoa no se da por despejado.
     */
    @Test
    void judgesATripWithTheDataOfEveryRegionItCrosses() throws Exception {
        var basque = new es.vistavial.domain.Camera("eus-9", "GI-20", Double.NaN, Direction.UNKNOWN,
                new es.vistavial.domain.GeoPoint(43.30, -2.00), "", "", "u", "Gobierno Vasco");
        var traffic = new FakeTraffic(List.of(camera("a", 10, Direction.UP), basque), List.of(), now.get());
        traffic.regionalUpdated = now.get().minusSeconds(3600);
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            users.removeAlarm(USER, users.alarms(USER).getFirst().id());
            users.addAlarm(USER, "07:40", "12345", List.of(users.addFavorite(USER, "GI-20", "eus-9", "GI20", 0, 0)));
            alerts.tick(MONDAY);
            alerts.tick(MONDAY.plusMinutes(2));
            String summary = api.recorded.calls.stream().filter(c -> c.text().contains("Mi trayecto · 07:40"))
                    .findFirst().orElseThrow().text();
            assertTrue(summary.contains("Datos de incidencias desactualizados"), summary);
        }
    }

    /** Si el bot se detiene tras programar una alerta y antes de enviarla, al volver a arrancar se envía. */
    @Test
    void deliversAlarmsThatWerePendingWhenTheBotStopped() throws Exception {
        var traffic = traffic();
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                // El carril nunca ejecuta la entrega: simula una caída justo después de programarla.
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> { })) {
            alerts.tick(MONDAY);
            alerts.tick(MONDAY.plusMinutes(2));
            assertEquals(0, delivered());
            assertEquals(1, users.pendingAlarms().size(), "Queda registrada como pendiente");
        }
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            alerts.tick(MONDAY.plusMinutes(2).plusSeconds(30));
            assertEquals(1, delivered(), "Se entrega tras el reinicio");
            assertTrue(users.pendingAlarms().isEmpty());
        }
    }

    /** Una alerta borrada mientras esperaba un reintento ya no se envía. */
    @Test
    void doesNotDeliverAlarmsDeletedWhileWaiting() throws Exception {
        api.failures = 1;
        var traffic = traffic();
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            alerts.tick(MONDAY);
            alerts.tick(MONDAY.plusMinutes(2)); // Falla.
            users.removeAlarm(USER, users.alarms(USER).getFirst().id());
            alerts.tick(MONDAY.plusMinutes(2).plusSeconds(15));
            assertEquals(0, delivered());
            assertTrue(users.pendingAlarms().isEmpty());
        }
    }

    /**
     * Una alerta borrada, o que caduca, mientras su envío espera en la cola ya no se envía: se comprueba otra
     * vez justo antes de enviarla.
     */
    @Test
    void doesNotDeliverAlarmsDeletedOrExpiredWhileQueued() throws Exception {
        var traffic = traffic();
        var held = new java.util.ArrayList<Runnable>(); // Cola del carril: los envíos esperan hasta liberarla.
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> held.add(task))) {
            alerts.tick(MONDAY);
            alerts.tick(MONDAY.plusMinutes(2)); // 07:40: queda en cola.
            assertEquals(1, held.size());
            users.removeAlarm(USER, users.alarms(USER).getFirst().id());
            held.removeFirst().run();
            assertEquals(0, delivered(), "Borrada mientras esperaba");
            assertTrue(users.pendingAlarms().isEmpty());

            users.addAlarm(USER, "07:45", "12345", List.of(users.favorites(USER).getFirst().id()));
            alerts.tick(MONDAY.plusMinutes(7)); // 07:45: queda en cola.
            assertEquals(1, held.size());
            now.set(MONDAY.plusMinutes(8).plus(AlertScheduler.PENDING_TTL).toInstant());
            held.removeFirst().run();
            assertEquals(0, sentAt("07:45"), "Caducada mientras esperaba");
            assertTrue(users.pendingAlarms().isEmpty());
        }
    }

    /**
     * Una alerta en cola de quien pierde el permiso o bloquea el bot se cancela, sin darla por entregada: no
     * se
     * envía ni se reintenta.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void cancelsQueuedAlarmsOfUsersWhoCannotReceiveThem(boolean denied) throws Exception {
        var traffic = traffic();
        var held = new java.util.ArrayList<Runnable>();
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> held.add(task))) {
            alerts.tick(MONDAY);
            alerts.tick(MONDAY.plusMinutes(2));
            assertEquals(1, held.size());
            if (denied) {
                bot.setAccessPolicy(user -> false);
            } else {
                users.setBlocked(USER, true);
            }
            held.removeFirst().run();
            assertEquals(0, delivered());
            assertTrue(users.pendingAlarms().isEmpty());
            assertTrue(users.sentKeys(USER, "").isEmpty(), "No se da por entregada");
        }
    }

    /** Repositorio que falla una vez al consultar si algo ya se envió. */
    private static UserRepository failingOnceOnWasSent(UserRepository real) {
        var failed = new java.util.concurrent.atomic.AtomicBoolean();
        return (UserRepository) java.lang.reflect.Proxy.newProxyInstance(UserRepository.class.getClassLoader(),
                new Class<?>[] {UserRepository.class}, (proxy, method, args) -> {
                    // Solo la consulta que se hace con la entrega ya reservada.
                    boolean reserving = java.util.Arrays.stream(Thread.currentThread().getStackTrace())
                            .anyMatch(f -> f.getMethodName().equals("deliver"));
                    if (method.getName().equals("wasSent") && reserving && !failed.getAndSet(true)) {
                        throw new IllegalStateException("Base de datos ocupada");
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    /**
     * Un error de la base de datos justo después de reservar una entrega no la deja reservada para siempre:
     * se
     * entrega en la comprobación siguiente.
     */
    @Test
    void aDatabaseErrorWhileReservingDoesNotLeaveTheDeliveryStuck() throws Exception {
        var traffic = traffic();
        try (var real = repository();
                var bot = new BotController(new Messenger(api), traffic, real, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(failingOnceOnWasSent(real), traffic, bot, now::get,
                        (user, task) -> task.run())) {
            alerts.tick(MONDAY);
            assertThrows(IllegalStateException.class, () -> alerts.tick(MONDAY.plusMinutes(2)));
            assertEquals(0, alerts.reserved(), "Sin reservas huérfanas");
            assertEquals(AlertScheduler.MAX_PARALLEL_DELIVERIES, alerts.freeDeliveries());
            alerts.tick(MONDAY.plusMinutes(2).plusSeconds(15));
            assertEquals(1, delivered());
        }
    }

    /** Si el carril rechaza la entrega (el bot se está deteniendo), se liberan su turno y sus claves. */
    @Test
    void aRejectedDeliveryReleasesItsTurnAndKeys() throws Exception {
        var traffic = traffic();
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> {
                    throw new java.util.concurrent.RejectedExecutionException("cerrando");
                })) {
            alerts.tick(MONDAY);
            alerts.tick(MONDAY.plusMinutes(2));
            assertEquals(0, alerts.reserved());
            assertEquals(AlertScheduler.MAX_PARALLEL_DELIVERIES, alerts.freeDeliveries());
            assertEquals(1, users.pendingAlarms().size(), "La alerta sigue pendiente para cuando vuelva");
        }
    }

    /**
     * Al cerrar con más entregas esperando turno de las que caben a la vez, las que esperan se abandonan sin
     * quedarse reservadas ni ejecutarse después.
     */
    @Test
    void closingAbandonsDeliveriesWaitingForATurn() throws Exception {
        var traffic = traffic();
        var held = new java.util.concurrent.CopyOnWriteArrayList<Runnable>();
        var users = repository();
        var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
        var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> held.add(task));
        try {
            long favorite = users.favorites(USER).getFirst().id();
            for (int n = 0; n < AlertScheduler.MAX_PARALLEL_DELIVERIES + 4; n++) {
                long user = 1000 + n;
                users.update(user, Setting.ACCEPTED, true);
                users.addAlarm(user, "07:40", "12345", List.of(users.addFavorite(user, "A-6", "a", "A6", 10, 10)));
            }
            alerts.tick(MONDAY);
            alerts.tick(MONDAY.plusMinutes(2));
            assertEquals(AlertScheduler.MAX_PARALLEL_DELIVERIES, held.size(), "Las demás esperan turno");
            alerts.close();
            Thread.sleep(200);
            assertEquals(AlertScheduler.MAX_PARALLEL_DELIVERIES, held.size(), "Ninguna espera se encola tras cerrar");
            held.forEach(Runnable::run);
            assertEquals(0, alerts.reserved(), "Sin reservas huérfanas");
            assertEquals(AlertScheduler.MAX_PARALLEL_DELIVERIES, alerts.freeDeliveries());
            assertTrue(favorite > 0);
        } finally {
            bot.close();
            users.close();
        }
    }

    /**
     * Al arrancar, una alerta que vence antes de leer las cámaras espera a que estén, sin gastar intentos ni
     * darse por entregada con el álbum vacío.
     */
    @Test
    void waitsForTheCamerasToLoadAfterStarting() throws Exception {
        var traffic = traffic();
        var cameras = traffic.catalog;
        traffic.catalog = new es.vistavial.application.CameraCatalog(List.of());
        traffic.pendingCameras = Set.of(es.vistavial.ports.TrafficSource.CAMERAS);
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            alerts.tick(MONDAY);
            // Más comprobaciones que intentos tiene una entrega fallida.
            for (int s = 0; s <= 60; s += 15) {
                alerts.tick(MONDAY.plusMinutes(2).plusSeconds(s));
            }
            assertEquals(0, delivered(), "Espera a las cámaras");
            assertEquals(1, users.pendingAlarms().size());
            traffic.catalog = cameras;
            traffic.pendingCameras = Set.of();
            alerts.tick(MONDAY.plusMinutes(3).plusSeconds(15));
            assertEquals(1, delivered());
            assertEquals(1, api.recorded.count("sendPhoto"), "Con su foto");
        }
    }

    /** Si las cámaras no llegan a leerse, la alerta no espera más de {@link AlertScheduler#CAMERA_WAIT}. */
    @Test
    void doesNotWaitForeverForTheCameras() throws Exception {
        var traffic = traffic();
        traffic.catalog = new es.vistavial.application.CameraCatalog(List.of());
        traffic.pendingCameras = Set.of(es.vistavial.ports.TrafficSource.CAMERAS);
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            alerts.tick(MONDAY);
            alerts.tick(MONDAY.plusMinutes(2));
            var late = MONDAY.plusMinutes(2).plus(AlertScheduler.CAMERA_WAIT).plusSeconds(15);
            now.set(late.toInstant());
            alerts.tick(late);
            assertEquals(1, delivered(), "Se envía lo que haya");
        }
    }

    /** Si el resumen llega y falla el álbum, el reintento envía solo el álbum (sin repetir el resumen). */
    @Test
    void retriesOnlyThePartThatFailed() throws Exception {
        var traffic = new FakeTraffic(List.of(camera("a", 10, Direction.UP), camera("b", 20, Direction.UP)), List.of(),
                now.get());
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            users.addAlarm(USER, "07:40", "12345", List.of(users.addFavorite(USER, "B", "b", "A6", 20, 20)));
            api.failMethod = "sendPhoto"; // Falla la primera vez que se envía la foto (álbum de una cámara).
            api.failures = 1;
            alerts.tick(MONDAY);
            alerts.tick(MONDAY.plusMinutes(2));
            alerts.tick(MONDAY.plusMinutes(2).plusSeconds(15));
            alerts.tick(MONDAY.plusMinutes(3));
            assertEquals(2, delivered(), "Un resumen por alerta (hay dos), sin repetirlo tras el fallo del álbum");
            assertEquals(2, api.recorded.count("sendPhoto"), "Las fotos de las dos alertas acaban llegando");
        }
    }

    /**
     * Si la foto llega y falla el mensaje de navegación que va detrás, no se vuelve a enviar la foto: la
     * alerta
     * ya está entregada.
     */
    @Test
    void doesNotResendThePhotosWhenOnlyTheNavigationFails() throws Exception {
        var traffic = traffic();
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            api.failMethod = "sendMessage";
            api.skip = 1; // El resumen pasa; falla el mensaje que va detrás de la foto.
            api.failures = 1;
            alerts.tick(MONDAY);
            alerts.tick(MONDAY.plusMinutes(2));
            alerts.tick(MONDAY.plusMinutes(2).plusSeconds(15));
            assertEquals(1, delivered(), "Un resumen");
            assertEquals(1, api.recorded.count("sendPhoto"), "Una foto");
        }
    }

    /** Lo mismo con un álbum de dos cámaras: un solo álbum. */
    @Test
    void doesNotResendTheAlbumWhenOnlyTheNavigationFails() throws Exception {
        var traffic = new FakeTraffic(List.of(camera("a", 10, Direction.UP), camera("b", 20, Direction.UP)), List.of(),
                now.get());
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            long b = users.addFavorite(USER, "B", "b", "A6", 20, 20);
            users.removeAlarm(USER, users.alarms(USER).getFirst().id());
            users.addAlarm(USER, "07:40", "12345", List.of(users.favorites(USER).getFirst().id(), b));
            api.failMethod = "sendMessage";
            api.skip = 1;
            api.failures = 1;
            alerts.tick(MONDAY);
            alerts.tick(MONDAY.plusMinutes(2));
            alerts.tick(MONDAY.plusMinutes(2).plusSeconds(15));
            assertEquals(1, api.recorded.count("sendMediaGroup"), "Un álbum");
        }
    }

    /**
     * Un aviso que espera en la cola se vuelve a comprobar justo antes de enviarlo: no se envía si el usuario
     * se
     * dio de baja, bloqueó el bot o perdió el permiso, ni si la incidencia ya no está.
     * Si sigue valiendo, llega una sola vez.
     */
    @ParameterizedTest
    @ValueSource(strings = {"baja", "bloqueo", "sin permiso", "resuelta", "vigente"})
    void revalidatesQueuedWarningsBeforeSendingThem(String change) throws Exception {
        var traffic = traffic();
        var p = camera("a", 10, Direction.UP).point();
        var held = new java.util.ArrayList<Runnable>();
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> held.add(task))) {
            users.removeAlarm(USER, users.alarms(USER).getFirst().id());
            users.update(USER, Setting.WARNINGS, true);
            traffic.incidents = List.of(es.vistavial.TestData.incident("x", "A-6", 10, 10, IncidentType.CLOSURE, p));
            alerts.tick(MONDAY);
            assertEquals(1, held.size());
            switch (change) {
                case "baja" -> users.update(USER, Setting.WARNINGS, false);
                case "bloqueo" -> users.setBlocked(USER, true);
                case "sin permiso" -> bot.setAccessPolicy(user -> false);
                case "resuelta" -> traffic.incidents = List.of();
                default -> { }
            }
            held.removeFirst().run();
            boolean valid = change.equals("vigente");
            assertEquals(valid ? 1 : 0, warnings(), change);
            alerts.tick(MONDAY.plusSeconds(15));
            held.forEach(Runnable::run);
            assertEquals(valid ? 1 : 0, warnings(), change + ": una sola vez");
        }
    }

    /** Un aviso que falla se reintenta en la comprobación siguiente aunque no llegue un parte nuevo. */
    @Test
    void retriesFailedWarningsWithinTheSameReport() throws Exception {
        api.failures = 1;
        var traffic = traffic();
        var p = camera("a", 10, Direction.UP).point();
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            users.removeAlarm(USER, users.alarms(USER).getFirst().id());
            users.update(USER, Setting.WARNINGS, true);
            traffic.incidents = List.of(es.vistavial.TestData.incident("x", "A-6", 10, 10, IncidentType.CLOSURE, p));
            alerts.tick(MONDAY);
            assertEquals(0, warnings(), "Primer intento fallido");
            alerts.tick(MONDAY.plusSeconds(15)); // Mismo parte.
            assertEquals(1, warnings(), "Reintentado sin esperar a otro parte");
            alerts.tick(MONDAY.plusSeconds(30));
            assertEquals(1, warnings(), "Y una sola vez");
        }
    }

    /**
     * Los intentos fallidos de un aviso se olvidan cuando su incidencia deja de publicarse: si reaparece,
     * vuelve a tener todos sus intentos.
     */
    @Test
    void forgetsFailedWarningsOfIncidentsThatVanish() throws Exception {
        api.failures = AlertScheduler.MAX_ATTEMPTS;
        var traffic = traffic();
        var p = camera("a", 10, Direction.UP).point();
        var closure = es.vistavial.TestData.incident("x", "A-6", 10, 10, IncidentType.CLOSURE, p);
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            users.removeAlarm(USER, users.alarms(USER).getFirst().id());
            users.update(USER, Setting.WARNINGS, true);
            traffic.incidents = List.of(closure);
            traffic.updated = now.get();
            alerts.tick(MONDAY); // Primer intento fallido.
            traffic.incidents = List.of();
            traffic.updated = now.get().plusSeconds(180);
            alerts.tick(MONDAY.plusMinutes(3)); // Deja de publicarse.
            traffic.incidents = List.of(closure);
            traffic.updated = now.get().plusSeconds(360);
            for (int i = 0; i < AlertScheduler.MAX_ATTEMPTS; i++) {
                alerts.tick(MONDAY.plusMinutes(6).plusSeconds(15L * i));
            }
            assertEquals(1, warnings(), "Reaparece con todos sus intentos: el tercero llega");
        }
    }

    /**
     * Cambios de hora: en marzo, una alerta de la hora que no existe (02:30) se envía al pasar a las 03:00;
     * en octubre, la de la hora que se repite se envía solo la primera vez.
     */
    @Test
    void handlesDaylightSavingTimeChanges() throws Exception {
        var traffic = traffic();
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            users.removeAlarm(USER, users.alarms(USER).getFirst().id());
            users.addAlarm(USER, "02:30", "1234567", List.of(users.favorites(USER).getFirst().id()));
            var madrid = java.time.ZoneId.of("Europe/Madrid");

            var spring = java.time.LocalDateTime.of(2026, 3, 29, 1, 58).atZone(madrid); // A las 02:00 pasan a ser 03:00.
            now.set(spring.toInstant());
            alerts.tick(spring);
            alerts.tick(spring.plusMinutes(3)); // 03:01 (horario de verano).
            assertEquals(1, sentAt("02:30"), "La alerta de una hora inexistente se envía al saltar la hora");

            var autumn = java.time.LocalDateTime.of(2026, 10, 25, 2, 25).atZone(madrid).withEarlierOffsetAtOverlap();
            now.set(autumn.toInstant());
            for (int minutes = 0; minutes <= 70; minutes += 5) { // De 02:25 (CEST) a 02:35 (CET), pasando por 02:30 dos veces.
                alerts.tick(autumn.plusMinutes(minutes));
            }
            assertEquals(2, sentAt("02:30"), "Una vez en marzo y una sola vez en octubre");
        }
    }

    /** Número de alertas «Mi trayecto» de la hora indicada entregadas. */
    private long sentAt(String clock) {
        return api.recorded.calls.stream().filter(c -> c.text().contains("Mi trayecto · " + clock)).count();
    }

    /**
     * Secuencia A → A+B con el primer envío retenido: el corte B, que llega en un parte nuevo mientras el
     * aviso de A sigue en cola, se avisa en cuanto aquel termina, una sola vez y sin repetir A, aunque no
     * llegue un tercer parte.
     */
    @Test
    void warnsAboutANewIncidentWhileAPreviousWarningIsStillQueued() throws Exception {
        var traffic = traffic();
        var p = camera("a", 10, Direction.UP).point();
        var held = new java.util.ArrayList<Runnable>(); // Cola del carril: los envíos esperan hasta liberarla.
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> held.add(task))) {
            users.removeAlarm(USER, users.alarms(USER).getFirst().id());
            users.update(USER, Setting.WARNINGS, true);
            var cutA = es.vistavial.TestData.incident("A", "A-6", 10, 10, IncidentType.CLOSURE, p);
            var cutB = es.vistavial.TestData.incident("B", "A-6", 12, 12, IncidentType.CLOSURE, p); // Dentro del margen del favorito (PK 10).

            traffic.incidents = List.of(cutA);
            alerts.tick(MONDAY); // Primer parte: el aviso de A queda en cola.
            assertEquals(1, held.size());

            traffic.incidents = List.of(cutA, cutB);
            traffic.updated = now.get().plusSeconds(15);
            alerts.tick(MONDAY.plusSeconds(15)); // Segundo parte, con A aún en cola: B no puede salir todavía.
            assertEquals(1, held.size(), "No se encola un aviso que repetiría A");

            held.forEach(Runnable::run); // Se libera la cola: sale el aviso de A.
            held.clear();
            alerts.tick(MONDAY.plusSeconds(30)); // Mismo parte: el usuario se revisa de nuevo.
            held.forEach(Runnable::run);
            held.clear();
            alerts.tick(MONDAY.plusSeconds(45));
            held.forEach(Runnable::run);

            assertEquals(2, warnings(), "Un aviso para A y otro para B");
            assertTrue(lastWarning().contains("A-6 PK 12") && !lastWarning().contains("A-6 PK 10"),
                    "El segundo aviso es solo de B");
        }
    }

    /** Número de avisos de incidencias enviados. */
    private long warnings() {
        return api.recorded.calls.stream().filter(c -> c.text().contains("Aviso en tus favoritos")).count();
    }

    /** Texto del último aviso de incidencias. */
    private String lastWarning() {
        return api.recorded.calls.stream().filter(c -> c.text().contains("Aviso en tus favoritos"))
                .reduce((a, b) -> b).orElseThrow().text();
    }

    /**
     * Si el último minuto revisado quedó en el futuro (el reloj del equipo se atrasó), las alertas no se
     * detienen hasta alcanzarlo: se sigue desde la hora actual.
     */
    @Test
    void keepsDeliveringAfterTheClockGoesBack() throws Exception {
        var traffic = traffic();
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            alerts.tick(MONDAY.plusDays(1)); // Reloj adelantado un día por error: se guarda el martes 07:38.
        }
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            alerts.tick(MONDAY.plusMinutes(2)); // Reloj corregido: lunes 07:40.
            assertEquals(1, delivered(), "La alerta de las 07:40 se envía sin esperar al martes");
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

    /** Publica una incidencia grave nueva en la A-6 y ejecuta una comprobación. */
    private void newClosure(FakeTraffic traffic, AlertScheduler alerts, int n) {
        traffic.incidents = List.of(es.vistavial.TestData.incident("n" + n, "A-6", 10, 10, IncidentType.CLOSURE,
                camera("a", 10, Direction.UP).point()));
        traffic.updated = now.get();
        traffic.revision = n + 1;
        alerts.tick(now.get().atZone(MONDAY.getZone()));
    }

    /**
     * Un parte que publica cortes nuevos sin parar no inunda al usuario: a partir del máximo se espera, y
     * lo que siga vigente se avisa al pasar el periodo, sin necesidad de un parte nuevo.
     */
    @Test
    void neverFloodsAUserWithWarnings() throws Exception {
        var traffic = traffic();
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> task.run())) {
            users.update(USER, Setting.WARNINGS, true);
            int sent = AlertScheduler.MAX_WARNING_MESSAGES;
            for (int n = 0; n < sent + 5; n++) {
                newClosure(traffic, alerts, n);
            }
            assertEquals(sent, warnings());
            now.set(now.get().plus(AlertScheduler.WARNING_WINDOW));
            traffic.updated = now.get();
            alerts.tick(now.get().atZone(MONDAY.getZone()));
            assertEquals(sent + 1, warnings(), "El último, que sigue vigente, llega después");
        }
    }

    /** En pausa no sale ningún aviso, ni siquiera uno ya encolado; al reanudar se avisa de lo vigente. */
    @Test
    void pausesWarningsForEveryone() throws Exception {
        var traffic = traffic();
        var queued = new java.util.ArrayList<Runnable>();
        try (var users = repository();
                var bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(), now::get);
                var alerts = new AlertScheduler(users, traffic, bot, now::get, (user, task) -> queued.add(task))) {
            users.update(USER, Setting.WARNINGS, true);
            newClosure(traffic, alerts, 0);
            assertEquals(1, queued.size());
            users.saveState(AlertScheduler.WARNINGS_PAUSED, "true");
            queued.removeFirst().run();
            newClosure(traffic, alerts, 1);
            assertEquals(0, queued.size());
            assertEquals(0, warnings());
            users.saveState(AlertScheduler.WARNINGS_PAUSED, "false");
            alerts.tick(now.get().atZone(MONDAY.getZone()));
            queued.removeFirst().run();
            assertEquals(1, warnings());
        }
    }
}
