/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import es.vistavial.TestData;
import es.vistavial.adapters.persistence.SqliteUserRepository;
import es.vistavial.domain.Camera;
import es.vistavial.domain.Direction;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.domain.IncidentType;
import es.vistavial.domain.Roads;
import es.vistavial.ports.MessageGateway;
import es.vistavial.ports.UserRepository.Setting;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Prueba de carga, bajo demanda ({@code mvn test -Dtest=LoadIT -Dsurefire.failIfNoSpecifiedTests=false}):
 * miles de usuarios con favoritos, avisos y alertas a la misma hora, contra un Telegram simulado con la
 * latencia de una red doméstica y el mismo límite de envíos que el cliente real.
 * Mide:
 *
 * <ol>
 *   <li>el cálculo de los avisos de incidencias para todos los suscritos cuando llega un parte nuevo;</li>
 * <li>cuánto tarda en recibir respuesta quien usa el bot mientras se envían cientos de alertas a la vez,
 * también si su propia alerta está entre ellas;</li>
 *   <li>cuánto tardan en responderse cientos de usuarios que escriben a la vez.</li>
 * </ol>
 */
class LoadIT {

    private static final int USERS = 5000;
    private static final int FAVORITES = 3;
    private static final int ALARMS = 600;
    private static final int BROWSERS = 150;
    private static final int CROWD = 300;
    /** Usuarios con alerta que, además, consultan algo mientras se envían. */
    private static final int OWNERS = 30;
    private static final ZoneId MADRID = ZoneId.of("Europe/Madrid");
    private static final Instant ALARM_TIME = ZonedDateTime.of(2026, 12, 9, 7, 30, 5, 0, MADRID).toInstant();
    private static final String[] ROADS = {"A-1", "A-2", "A-3", "A-4", "A-5", "A-6", "A-7", "AP-7", "M-30", "M-40"};

    @TempDir
    Path dir;

    /**
     * Telegram simulado: 60 ms de red por llamada y el mismo reparto de envíos que {@link TelegramClient} (25
     * por segundo).
     * Mide, para los chats marcados, el tiempo hasta su primera respuesta visible.
     */
    static final class SlowTelegram implements MessageGateway {
        private final SendLimiter limiter = new SendLimiter(25, 30);
        private final AtomicInteger messageIds = new AtomicInteger(100);
        final AtomicLong messages = new AtomicLong();
        /** Chats que esperan respuesta → instante en que escribieron. */
        final ConcurrentMap<Long, Long> waiting = new ConcurrentHashMap<>();
        /** Tiempos de respuesta, en ms. */
        final ConcurrentLinkedQueue<Long> latencies = new ConcurrentLinkedQueue<>();
        /**
         * Chats cuya respuesta se reconoce por un texto (los que también reciben su alerta, que no cuenta
         * como respuesta) → ese texto.
         */
        final ConcurrentMap<Long, String> markers = new ConcurrentHashMap<>();
        /** Tiempos de respuesta de los chats con {@link #markers}, en ms. */
        final ConcurrentLinkedQueue<Long> markedLatencies = new ConcurrentLinkedQueue<>();
        private final long networkMillis;
        private final boolean limited;

        /**
         * @param networkMillis latencia de cada llamada
         * @param limited       si aplica el límite de envíos (sin él, solo se mide el cálculo)
         */
        SlowTelegram(long networkMillis, boolean limited) {
            this.networkMillis = networkMillis;
            this.limited = limited;
        }

        @Override
        public JsonNode call(String method, Map<String, Object> fields, Map<String, byte[]> uploads) throws Exception {
            if (limited) {
                messages.addAndGet(limiter.acquire(method, fields));
            } else if (SendLimiter.counts(method)) {
                messages.incrementAndGet();
            }
            if (networkMillis > 0) {
                Thread.sleep(networkMillis);
            }
            if (SendLimiter.counts(method) && fields.get("chat_id") instanceof Number chat) {
                String marker = markers.get(chat.longValue());
                String text = String.valueOf(fields.getOrDefault("text", fields.getOrDefault("caption", "")));
                if (marker == null) {
                    Long start = waiting.remove(chat.longValue());
                    if (start != null) {
                        latencies.add((System.nanoTime() - start) / 1_000_000);
                    }
                } else if (text.contains(marker)) {
                    Long start = waiting.remove(chat.longValue());
                    if (start != null) {
                        markers.remove(chat.longValue());
                        markedLatencies.add((System.nanoTime() - start) / 1_000_000);
                    }
                }
            }
            return switch (method) {
                case "sendMessage", "sendPhoto", "sendVenue" ->
                        TelegramClient.JSON.valueToTree(Map.of("message_id", messageIds.incrementAndGet()));
                default -> TelegramClient.JSON.valueToTree(true);
            };
        }
    }

    private static Camera camera(int road, int pk, Direction direction) {
        String name = ROADS[road];
        return new Camera(name + "-" + pk + direction.name().charAt(0), name, pk, direction,
                new GeoPoint(39.5 + road * 0.25 + pk / 400.0, -4.5 + road * 0.2 + pk / 400.0),
                "DESTINO", "MADRID", "https://example.test/" + name + pk + ".jpg", "DGT");
    }

    private static JsonNode message(long user, String text, int updateId) {
        return TelegramClient.JSON.valueToTree(Map.of("update_id", updateId, "message", Map.of(
                "message_id", 10, "chat", Map.of("id", user, "type", "private"),
                "from", Map.of("id", user, "language_code", "es"), "date", ALARM_TIME.getEpochSecond(),
                "text", text)));
    }

    private static String stats(List<Long> values) {
        var sorted = values.stream().sorted().toList();
        if (sorted.isEmpty()) {
            return "sin datos";
        }
        return "mediana " + sorted.get(sorted.size() / 2) + " ms · p95 " + sorted.get((int) (sorted.size() * 0.95))
                + " ms · máx " + sorted.getLast() + " ms (" + sorted.size() + ")";
    }

    /**
     * Con {@link #USERS} usuarios en una base de datos real, mide en tres fases: el cálculo de los avisos de
     * incidencias, las alertas de una misma hora mientras otros usuarios consultan (nadie espera más de 3 s)
     * y {@link #CROWD} usuarios escribiendo a la vez (todos reciben respuesta).
     *
     * @throws Exception si falla la base de datos o el envío simulado
     */
    @Test
    void servesThousandsOfUsers() throws Exception {
        var random = new Random(42);
        var cameras = new ArrayList<Camera>();
        for (int road = 0; road < ROADS.length; road++) {
            for (int pk = 0; pk <= 590; pk += 10) {
                cameras.add(camera(road, pk, Direction.UP));
                cameras.add(camera(road, pk + 1, Direction.DOWN));
            }
        }
        var incidents = new ArrayList<Incident>();
        for (int n = 0; n < 300; n++) {
            Camera near = cameras.get(random.nextInt(cameras.size()));
            incidents.add(TestData.incident("load" + n, near.road(), near.pk(), near.pk() + 1,
                    n % 3 == 0 ? IncidentType.CLOSURE : IncidentType.ACCIDENT, near.point()));
        }
        var clock = new AtomicReference<>(ALARM_TIME.minus(Duration.ofHours(1)));
        var traffic = new FakeTraffic(cameras, incidents, clock.get());
        String alarmClock = ALARM_TIME.atZone(MADRID).toLocalTime().withSecond(0).toString();

        try (var users = new SqliteUserRepository(dir.resolve("bot.db"), 25, 5, "es")) {
            long setup = System.nanoTime();
            for (long user = 1; user <= USERS; user++) {
                users.update(user, Setting.ACCEPTED, true);
                users.update(user, Setting.WARNINGS, true);
                for (int f = 0; f < FAVORITES; f++) {
                    Camera c = cameras.get(random.nextInt(cameras.size()));
                    users.addFavorite(user, c.road() + " " + c.pk(), c.id(), Roads.key(c.road()), c.pk(), c.pk());
                }
                if (user <= ALARMS) {
                    var ids = users.favorites(user).stream().map(f -> f.id()).limit(2).toList();
                    users.addAlarm(user, alarmClock, "1234567", ids);
                }
            }
            System.out.printf("Preparación: %d usuarios, %d favoritos, %d alertas en %d ms%n", USERS,
                    USERS * FAVORITES, ALARMS, (System.nanoTime() - setup) / 1_000_000);

            // 1.
            // Avisos de incidencias: primer parte (avisa a casi todos), un parte nuevo sin cambios y uno con
            // una incidencia más.
            // Envío instantáneo: solo se mide el cálculo.
            var fast = new SlowTelegram(0, false);
            try (var bot = new BotController(new Messenger(fast), traffic, users, traffic, Set.of(), clock::get);
                    var alerts = new AlertScheduler(users, traffic, bot, clock::get, (user, task) -> task.run())) {
                traffic.updated = clock.get();
                traffic.revision = 1;
                long t = System.nanoTime();
                alerts.tick(clock.get().atZone(MADRID));
                long first = (System.nanoTime() - t) / 1_000_000;
                long sentFirst = fast.messages.get();
                traffic.revision = 2;
                t = System.nanoTime();
                alerts.tick(clock.get().plusSeconds(15).atZone(MADRID));
                long unchanged = (System.nanoTime() - t) / 1_000_000;
                var extra = new ArrayList<>(incidents);
                Camera c = cameras.get(7);
                extra.add(TestData.incident("nueva", c.road(), c.pk(), c.pk(), IncidentType.CLOSURE, c.point()));
                traffic.incidents = extra;
                traffic.revision = 3;
                t = System.nanoTime();
                alerts.tick(clock.get().plusSeconds(30).atZone(MADRID));
                long oneMore = (System.nanoTime() - t) / 1_000_000;
                System.out.printf("Avisos · primer parte: %d ms (%d mensajes) · parte sin cambios: %d ms · "
                        + "con una incidencia nueva: %d ms%n", first, sentFirst, unchanged, oneMore);
            }

            // 2. Alertas de las 07:30 mientras otros usuarios consultan cámaras.
            clock.set(ALARM_TIME);
            traffic.updated = ALARM_TIME;
            var telegram = new SlowTelegram(60, true);
            try (var bot = new BotController(new Messenger(telegram), traffic, users, traffic, Set.of(), clock::get);
                    var alerts = new AlertScheduler(users, traffic, bot, clock::get)) {
                long start = System.nanoTime();
                alerts.tick(ALARM_TIME.atZone(MADRID));
                assertEquals(ALARMS, users.pendingAlarms().size(), "Todas las alertas de la hora, pendientes");
                var updateIds = new AtomicInteger(1);
                for (int o = 1; o <= OWNERS; o++) {
                    long user = o * (ALARMS / OWNERS); // Tienen alerta: su respuesta es la ayuda, no la alerta.
                    telegram.markers.put(user, "Cómo usar Vista Vial");
                    telegram.waiting.put(user, System.nanoTime());
                    bot.enqueue(message(user, "/ayuda", updateIds.getAndIncrement()));
                }
                for (int b = 0; b < BROWSERS; b++) {
                    long user = 2000 + b; // No tienen alerta: cada respuesta es suya.
                    telegram.waiting.put(user, System.nanoTime());
                    bot.enqueue(message(user, "A-6 km 20", updateIds.getAndIncrement()));
                    Thread.sleep(100);
                }
                // Las alertas pendientes se dan por entregadas en las comprobaciones siguientes (cada 15 s en
                // el bot).
                long alarmsDone = 0;
                while ((!users.pendingAlarms().isEmpty() || !telegram.waiting.isEmpty())
                        && System.nanoTime() - start < Duration.ofMinutes(10).toNanos()) {
                    Thread.sleep(1000);
                    alerts.tick(ALARM_TIME.atZone(MADRID));
                    if (alarmsDone == 0 && users.pendingAlarms().isEmpty()) {
                        alarmsDone = (System.nanoTime() - start) / 1_000_000;
                    }
                }
                var browsing = List.copyOf(telegram.latencies);
                var owners = List.copyOf(telegram.markedLatencies);
                assertEquals(BROWSERS, browsing.size(), "Todos los que consultaron recibieron respuesta");
                assertEquals(OWNERS, owners.size(), "También los que tenían su alerta en curso");
                String date = ALARM_TIME.atZone(MADRID).toLocalDate().toString();
                long confirmed = users.alarms().stream()
                        .filter(a -> users.wasSent(a.user(), "alarm:" + a.id() + ":" + date)).count();
                System.out.printf("Alertas · %d de %d entregadas en %d s (%d mensajes) · quien consulta mientras tanto: "
                        + "%s · con su alerta en curso: %s%n", confirmed, ALARMS, alarmsDone / 1000,
                        telegram.messages.get(), stats(browsing), stats(owners));
                assertTrue(users.pendingAlarms().isEmpty(), "Ninguna alerta pendiente");
                assertEquals(ALARMS, confirmed, "Todas registradas como entregadas (no abandonadas)");
                assertTrue(browsing.stream().allMatch(ms -> ms < 3000),
                        "Las alertas en curso no retrasan a quien usa el bot: " + stats(browsing));

                // 3. Cientos de usuarios escriben a la vez (sin alertas en curso).
                telegram.waiting.clear();
                telegram.latencies.clear();
                long crowdStart = System.nanoTime();
                for (int u = 0; u < CROWD; u++) {
                    long user = 3000 + u;
                    telegram.waiting.put(user, System.nanoTime());
                    bot.enqueue(message(user, "A-6 km 20", updateIds.getAndIncrement()));
                }
                while (telegram.latencies.size() < CROWD
                        && System.nanoTime() - crowdStart < Duration.ofMinutes(5).toNanos()) {
                    Thread.sleep(200);
                }
                System.out.printf("%d usuarios a la vez · respondidos en %d s · %s%n", CROWD,
                        (System.nanoTime() - crowdStart) / 1_000_000_000, stats(List.copyOf(telegram.latencies)));
                assertEquals(CROWD, telegram.latencies.size(), "Todos recibieron respuesta");
            }
        }
    }
}
