/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import es.vistavial.adapters.cache.ImageCache;
import es.vistavial.adapters.dgt.HttpFetcher;
import es.vistavial.adapters.dgt.TrafficFeeds;
import es.vistavial.adapters.persistence.SqliteUserRepository;
import es.vistavial.domain.Camera;
import es.vistavial.domain.Roads;
import es.vistavial.ports.TrafficSource;
import es.vistavial.ports.UserRepository.Setting;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Prueba de integración con los datos reales de la DGT, del Servei Català de Trànsit y de Open Data Euskadi
 * (requiere Internet).
 * Recorre todas las pantallas con un Telegram falso que valida HTML, longitudes y botones de cada mensaje.
 *
 * <pre>mvn test -Dtest=LiveDgtIT -Dsurefire.failIfNoSpecifiedTests=false</pre>
 */
class LiveDgtIT {

    @TempDir
    Path dir;

    private int update = 1;
    private RecordingGateway api;

    /** Descarga las publicaciones reales y recorre todas las pantallas en ambos idiomas. */
    @Test
    void walksEveryScreenWithRealData() throws Exception {
        var config = new Properties();
        config.setProperty("sct.enabled", "true");
        config.setProperty("vitoria.enabled", "true");
        var http = new HttpFetcher();
        api = new RecordingGateway();
        try (var feeds = new TrafficFeeds(http, config);
                var users = new SqliteUserRepository(dir.resolve("live.db"), 25, 5, "es");
                var bot = new BotController(new Messenger(api), feeds, users, new ImageCache(http, ImageCache.DEFAULT_FRESH_SECONDS), Set.of(1L),
                        Instant::now)) {
            feeds.start();
            bot.rateLimit = Integer.MAX_VALUE;
            long deadline = System.currentTimeMillis() + 90_000;
            while (System.currentTimeMillis() < deadline && (feeds.cameras().size() < 1000
                    || feeds.updated(TrafficSource.INCIDENTS) == null || feeds.updated(TrafficSource.PANELS) == null
                    || feeds.updated("sct") == null || feeds.updated("euskadi") == null
                    || feeds.updated(TrafficSource.SCT_INCIDENTS) == null
                    || feeds.updated(TrafficSource.EUSKADI_INCIDENTS) == null)) {
                Thread.sleep(500);
            }
            System.out.println("Fuentes: " + feeds.status());
            assertTrue(feeds.cameras().size() > 1000, "Catálogo de cámaras de la DGT");
            // No se exige un número de incidencias (un día tranquilo puede tener pocas): basta con que el
            // parte se haya leído correctamente.
            assertTrue(feeds.status().get(TrafficSource.INCIDENTS).healthy(), "Parte de incidencias de la DGT");
            assertTrue(feeds.cameras().all().stream().anyMatch(c -> c.source().startsWith("Servei")), "SCT");
            assertTrue(feeds.cameras().all().stream().anyMatch(c -> c.source().equals("Gobierno Vasco")), "Euskadi");
            for (String source : List.of("sct", "euskadi", TrafficSource.SCT_INCIDENTS,
                    TrafficSource.EUSKADI_INCIDENTS)) {
                assertTrue(feeds.status().get(source).healthy(), "Fuente autonómica " + source);
            }

            users.update(1, Setting.ACCEPTED, true);
            for (String language : List.of("es", "en")) {
                users.update(1, Setting.LANGUAGE, language);
                walk(bot, api, feeds);
            }
            users.update(1, Setting.PLAIN_TEXT, true);
            send(bot, "/menu");
            send(bot, "/incidencias");

            var byMethod = api.calls.stream().collect(Collectors.groupingBy(RecordingGateway.Call::method,
                    Collectors.counting()));
            System.out.println("Llamadas validadas: " + byMethod);
            assertTrue(byMethod.getOrDefault("sendPhoto", 0L) + byMethod.getOrDefault("editMessageMedia", 0L) > 10,
                    "Se han descargado y enviado imágenes reales");
        }
    }

    /** Recorre menús, todas las carreteras, provincias, una muestra de cámaras, incidencias, rutas y ajustes. */
    private void walk(BotController bot, RecordingGateway api, TrafficFeeds feeds) {
        send(bot, "/start");
        press(bot, "accept");
        for (String group : List.of("HIGHWAY", "NATIONAL", "OTHER")) {
            for (int page = 0; page < 6; page++) {
                press(bot, "grp:" + group + ":" + page);
            }
        }
        // Todas las carreteras con cámaras: tramos y sentidos.
        for (String road : feeds.cameras().roadNames()) {
            String key = Roads.key(road);
            press(bot, "road:" + key);
            feeds.cameras().road(road).stream().filter(Camera::hasPk)
                    .map(c -> (int) Math.floor(c.pk() / 50) * 50).distinct().limit(2)
                    .forEach(lo -> {
                        press(bot, "rng:" + key + ":" + lo);
                        press(bot, "rl:" + key + ":" + lo + ":BOTH:0");
                    });
        }
        // Una muestra de cámaras repartida por el catálogo (descarga real de imágenes).
        var sample = feeds.cameras().all().stream().sorted(Comparator.comparing(Camera::id)).toList();
        for (int i = 0; i < sample.size(); i += Math.max(1, sample.size() / 12)) {
            Camera c = sample.get(i);
            press(bot, "cam:" + c.id());
            press(bot, "nx:" + c.id());
            press(bot, "op:" + c.id());
        }
        // Cataluña y el País Vasco: cámaras de cada organismo (descarga real de sus imágenes), carreteras con
        // cámaras sin PK y búsquedas por texto.
        for (String prefix : List.of("sct-", "eus-")) {
            feeds.cameras().all().stream().filter(c -> c.id().startsWith(prefix))
                    .sorted(Comparator.comparing(Camera::id)).limit(6).forEach(c -> press(bot, "cam:" + c.id()));
        }
        var mixed = feeds.cameras().roadNames().stream()
                .filter(r -> feeds.cameras().road(r).stream().anyMatch(Camera::hasPk)
                        && feeds.cameras().road(r).stream().anyMatch(c -> !c.hasPk()))
                .toList();
        mixed.forEach(r -> press(bot, "rnp:" + Roads.key(r) + ":0"));
        System.out.println("Carreteras con cámaras con y sin PK: " + mixed.stream()
                .map(r -> r + " (" + feeds.cameras().road(r).stream().filter(c -> !c.hasPk()).count() + " sin PK)")
                .toList());
        System.out.println("Carreteras solo con cámaras sin PK: " + feeds.cameras().roadNames().stream()
                .filter(r -> feeds.cameras().road(r).stream().noneMatch(Camera::hasPk))
                .map(r -> r + " (" + feeds.cameras().road(r).size() + ")").toList());
        send(bot, "C-32");
        for (String municipality : List.of("Getafe", "/cerca Donostia", "/cerca Mieres", "/cerca alcala", "Girona",
                "/carreteras A Coruña", "/cerca xyzzy")) {
            send(bot, municipality);
        }
        press(bot, "mun:33037");
        send(bot, "A-8 km 100");
        send(bot, "GI-20");
        send(bot, "A-6 km 20");
        send(bot, "AP-7 km 300 decreciente");
        send(bot, "N-I 101");
        // Incidencias: todas las provincias y carreteras, todas las páginas.
        press(bot, "inc");
        for (int page = 0; page < 4; page++) {
            press(bot, "iprov:" + page);
            press(bot, "iroads:" + page);
        }
        feeds.incidents().stream().map(i -> Roads.titleCase(i.province())).filter(p -> !p.isBlank()).distinct()
                .forEach(p -> press(bot, "ip:" + Views.shorten(p, 40) + ":0"));
        feeds.incidents().stream().map(i -> Roads.key(i.road())).filter(r -> !r.isBlank()).distinct().limit(150)
                .forEach(r -> press(bot, "ir:" + r + ":0"));
        for (int page = 0; page < 3; page++) {
            press(bot, "iw:" + page);
        }
        // Ubicaciones: Madrid, Barcelona, Bilbao, Donostia, Girona, Sevilla, Puerto de Navacerrada.
        for (double[] p : new double[][] {{40.4168, -3.7038}, {41.3874, 2.1686}, {43.2630, -2.9350},
                {43.3183, -1.9812}, {41.9794, 2.8214}, {37.3891, -5.9845}, {40.7930, -4.0128}}) {
            location(bot, p[0], p[1]);
            press(bot, "in:0");
            press(bot, "in:1");
            press(bot, "panels");
        }
        send(bot, "/ruta");
        send(bot, "40.4168,-3.7038 / 39.8628,-4.0273");
        press(bot, "album");
        send(bot, "/ajustes");
        send(bot, "/ayuda");
        send(bot, "/stats");
        assertEquals(0, api.calls.stream().filter(c -> c.text().contains("No he podido completar")
                || c.text().contains("couldn't complete")).count(), "Ninguna pantalla ha fallado");
    }

    /** Mensaje vacío del chat de prueba. */
    private Map<String, Object> message() {
        var m = new HashMap<String, Object>();
        m.put("message_id", 10);
        m.put("chat", Map.of("id", 1, "type", "private"));
        m.put("from", Map.of("id", 1));
        m.put("date", Instant.now().getEpochSecond());
        return m;
    }

    /** Escribe un texto y comprueba la navegación. */
    private void send(BotController bot, String text) {
        var m = message();
        m.put("text", text);
        int before = api.calls.size();
        bot.handle(TelegramClient.JSON.valueToTree(Map.of("update_id", update++, "message", m)));
        api.assertCanGoHome(before);
    }

    /** Envía una ubicación y comprueba la navegación. */
    private void location(BotController bot, double lat, double lon) {
        var m = message();
        m.put("location", Map.of("latitude", lat, "longitude", lon));
        int before = api.calls.size();
        bot.handle(TelegramClient.JSON.valueToTree(Map.of("update_id", update++, "message", m)));
        api.assertCanGoHome(before);
    }

    /** Pulsa una acción y comprueba la navegación. */
    private void press(BotController bot, String action) {
        int before = api.calls.size();
        bot.handle(TelegramClient.JSON.valueToTree(Map.of("update_id", update++, "callback_query",
                Map.of("id", "cb", "from", Map.of("id", 1), "data", Keyboard.VERSION + ":" + action,
                        "message", message()))));
        api.assertCanGoHome(before);
    }
}
