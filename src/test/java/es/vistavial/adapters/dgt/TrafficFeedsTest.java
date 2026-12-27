/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.dgt;

import static es.vistavial.TestData.resource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.HttpServer;
import es.vistavial.domain.Region;
import es.vistavial.ports.TrafficSource;
import es.vistavial.ports.TrafficSource.FeedStatus;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/** Descargas periódicas de todas las fuentes contra un servidor HTTP local que sirve los documentos de prueba. */
class TrafficFeedsTest {

    private HttpServer server;
    private String base;
    /** Peticiones recibidas por documento. */
    private final Map<String, AtomicInteger> requests = new ConcurrentHashMap<>();
    private TrafficFeeds feeds;
    /** Día de las últimas incidencias de la página vasca. */
    private volatile LocalDate basqueDay = LocalDate.now(ZoneId.of("Europe/Madrid"));
    /** Fecha de las copias de la DGT de las incidencias autonómicas. */
    private volatile Instant backupPublished = Instant.now();
    /** Cabecera {@code Last-Modified} de las respuestas, o {@code null}. */
    private volatile String lastModified;

    /**
     * Arranca un servidor que responde {@code /NOMBRE} con el documento de prueba {@code datex/NOMBRE} y
     * {@code /NOMBRE?_page=N} con {@code datex/NOMBRE_N.json} (catálogo paginado de Euskadi); 404 si no
     * existe.
     */
    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String name = exchange.getRequestURI().getPath().substring(1);
            String query = exchange.getRequestURI().getQuery();
            if (query != null && query.startsWith("_page=")) {
                name += "_" + query.substring("_page=".length()) + ".json";
            }
            requests.computeIfAbsent(name, k -> new AtomicInteger()).incrementAndGet();
            InputStream in = TrafficFeedsTest.class.getResourceAsStream("/datex/" + name);
            if (in == null) {
                exchange.sendResponseHeaders(404, -1);
            } else {
                // La página vasca se rechaza si no tiene novedades en un día: se sirve con la fecha de hoy.
                byte[] body = new String(in.readAllBytes(), StandardCharsets.UTF_8)
                        .replace("27/12/2026", basqueDay.format(DateTimeFormatter.ofPattern("dd/MM/yyyy")))
                        .replaceAll("2026-12-03T22:45:[0-9.]+\\+01:00", backupPublished.toString())
                        .getBytes(StandardCharsets.UTF_8);
                if (lastModified != null) {
                    exchange.getResponseHeaders().set("Last-Modified", lastModified);
                }
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    /** Detiene las descargas y el servidor. */
    @AfterEach
    void stop() {
        if (feeds != null) {
            feeds.close();
        }
        server.stop(0);
    }

    /** Configuración que dirige cada fuente a su documento de prueba en el servidor local. */
    private Properties config() {
        var config = new Properties();
        config.setProperty("cameras.url", base + "cameras.xml");
        config.setProperty("incidents.url", base + "incidents.xml");
        config.setProperty("panel.locations.url", base + "vms_devices.xml");
        config.setProperty("panels.url", base + "vms.xml");
        config.setProperty("sct.url", base + "sct.xml");
        config.setProperty("sct.incidents.url", base + "sct_live.xml");
        config.setProperty("sct.incidents.backup.url", base + "sct_incidents.xml");
        config.setProperty("euskadi.url", base + "euskadi_cameras");
        config.setProperty("euskadi.incidents.url", base + "euskadi_live.html");
        config.setProperty("euskadi.incidents.backup.url", base + "euskadi_incidents.xml");
        config.setProperty("vitoria.url", base + "vitoria.json");
        return config;
    }

    /** Arranca las descargas y espera (como mucho 10 s) a que todas las fuentes hayan terminado su primer intento. */
    private Map<String, FeedStatus> startAndWait(Properties config) throws InterruptedException {
        feeds = new TrafficFeeds(new HttpFetcher(), config);
        feeds.start();
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (feeds.status().values().stream().anyMatch(s -> !s.healthy() && s.lastError().equals("pendiente"))) {
            assertTrue(System.nanoTime() < deadline, "Las fuentes no terminan: " + feeds.status());
            Thread.sleep(10);
        }
        return feeds.status();
    }

    /**
     * Al arrancar se descargan todas las fuentes activadas: las cámaras de la DGT, el SCT, Euskadi y Vitoria
     * forman un solo catálogo, los paneles muestran su mensaje, cada fuente consta como correcta y
     * «Actualizar» las repite.
     */
    @Test
    void downloadsEverySourceIntoOneCatalog() throws Exception {
        var config = config();
        config.setProperty("vitoria.enabled", "true");
        var status = startAndWait(config);
        assertEquals(Set.of("cameras", "incidents", "panel.locations", "panels", "sct", "sct.incidents", "euskadi",
                "euskadi.incidents", "vitoria"), status.keySet());
        status.values().forEach(s -> assertTrue(s.healthy(), s.toString()));
        assertEquals(4, status.get("cameras").records());

        var catalog = feeds.cameras();
        for (var cameras : java.util.List.of(DgtParsers.cameras(resource("cameras.xml")),
                RegionalParsers.sct(resource("sct.xml")), RegionalParsers.vitoria(resource("vitoria.json")),
                RegionalParsers.euskadi(page -> resource("euskadi_cameras_" + page + ".json")))) {
            String id = cameras.rows().getFirst().id();
            assertTrue(catalog.get(id).isPresent(), "Falta la cámara " + id + " en el catálogo combinado");
        }
        assertEquals(1, requests.get("euskadi_cameras_2.json").get(), "Lee todas las páginas de Euskadi");

        var panel = DgtParsers.panels(resource("vms_devices.xml")).rows().stream()
                .filter(p -> p.id().equals("61441")).findFirst().orElseThrow();
        var messages = feeds.panelsNear(panel.point(), 1, 5);
        assertEquals("VELOCIDAD CONTROLADA POR RADAR", messages.getFirst().text());

        assertEquals(DgtParsers.cameras(resource("cameras.xml")).published(), feeds.updated(TrafficSource.CAMERAS),
                "Fecha de publicación del catálogo");
        assertEquals(status.get("incidents").updated(), feeds.updated(TrafficSource.INCIDENTS));
        assertNull(feeds.updated("desconocida"), "Una fuente que no existe no tiene fecha");

        int before = requests.get("incidents.xml").get();
        feeds.refresh();
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (requests.get("incidents.xml").get() == before) {
            assertTrue(System.nanoTime() < deadline, "«Actualizar» vuelve a descargar el parte");
            Thread.sleep(10);
        }
    }

    /**
     * Las fuentes autonómicas se pueden desactivar (Vitoria lo está por defecto) y una fuente que falla
     * consta con su error sin impedir que las demás se carguen.
     */
    @Test
    void skipsDisabledSourcesAndReportsFailures() throws Exception {
        var config = config();
        config.setProperty("sct.enabled", "false");
        config.setProperty("euskadi.enabled", " false ");
        config.setProperty("panels.url", base + "no-existe.xml");
        var status = startAndWait(config);
        assertEquals(Set.of("cameras", "incidents", "panel.locations", "panels"), status.keySet());
        assertFalse(status.get("panels").healthy());
        assertTrue(status.get("panels").lastError().contains("404"), status.get("panels").lastError());
        assertNull(feeds.updated(TrafficSource.PANELS), "Nunca se ha leído");
        assertTrue(status.get("cameras").healthy());
        assertEquals(4, feeds.cameras().all().size(), "Solo las de la DGT");
        assertFalse(requests.containsKey("sct.xml") || requests.containsKey("vitoria.json"));
    }

    /** Fecha con el formato de las cabeceras HTTP. */
    private static String httpDate(Instant instant) {
        return DateTimeFormatter.RFC_1123_DATE_TIME.format(instant.atZone(ZoneOffset.UTC));
    }

    /** Las incidencias autonómicas se leen de su organismo; la copia de la DGT ni se pide. */
    @Test
    void readsRegionalIncidentsFromTheirOwnOrganisation() throws Exception {
        Instant published = Instant.now().minusSeconds(600).truncatedTo(ChronoUnit.SECONDS);
        lastModified = httpDate(published);
        var status = startAndWait(config());
        assertEquals(7, status.get(TrafficSource.SCT_INCIDENTS).records());
        assertEquals(published, feeds.incidentsPublished(Region.CATALONIA), "Fecha del fichero");
        assertTrue(feeds.incidents().stream().anyMatch(i -> i.road().equals("A-4102")), "Accidente de Vitoria");
        assertFalse(requests.containsKey("sct_incidents.xml") || requests.containsKey("euskadi_incidents.xml"));
    }

    /** Si la fuente directa se congela, se usa la copia de la DGT. */
    @Test
    void fallsBackToTheDgtCopy() throws Exception {
        lastModified = httpDate(Instant.now().minus(3, ChronoUnit.HOURS));
        basqueDay = basqueDay.minusDays(3);
        var status = startAndWait(config());
        assertTrue(status.get(TrafficSource.SCT_INCIDENTS).healthy());
        assertTrue(status.get(TrafficSource.EUSKADI_INCIDENTS).healthy());
        assertTrue(feeds.incidents().stream().anyMatch(i -> i.road().equals("GIP-5101")), "Copia del SCT");
        assertTrue(feeds.incidents().stream().anyMatch(i -> i.road().equals("A-132")), "Copia vasca");
    }

    /**
     * Si las dos están congeladas, la fuente consta con error, no se muestran sus incidencias y el aviso, con
     * su nombre y la fecha de los datos, sale una sola vez aunque se repita la descarga.
     */
    @Test
    void warnsOnceWhenBothSourcesAreFrozen() throws Exception {
        Instant frozen = Instant.now().minus(3, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
        lastModified = httpDate(frozen);
        backupPublished = frozen;
        var logged = new ListAppender<ILoggingEvent>();
        logged.list = new CopyOnWriteArrayList<>();
        logged.start();
        var logger = (Logger) LoggerFactory.getLogger(TrafficFeeds.class);
        logger.addAppender(logged);
        try {
            var status = startAndWait(config());
            assertFalse(status.get(TrafficSource.SCT_INCIDENTS).healthy());
            assertNull(feeds.incidentsPublished(Region.CATALONIA));
            for (int round = 2; round <= 3; round++) {
                // El siguiente intento se descarta si el anterior no ha terminado del todo: se insiste.
                long deadline = System.nanoTime() + 10_000_000_000L;
                while (requests.get("sct_incidents.xml").get() < round) {
                    assertTrue(System.nanoTime() < deadline, "Se vuelve a intentar");
                    feeds.refresh();
                    Thread.sleep(50);
                }
            }
        } finally {
            logger.detachAppender(logged);
        }
        var warnings = logged.list.stream().filter(e -> e.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage).filter(m -> m.contains(TrafficSource.SCT_INCIDENTS)).toList();
        assertEquals(1, warnings.size(), warnings.toString());
        assertTrue(warnings.getFirst().contains(frozen.toString()), warnings.getFirst());
    }
}
