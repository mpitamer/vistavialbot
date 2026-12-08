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

import com.sun.net.httpserver.HttpServer;
import es.vistavial.ports.TrafficSource;
import es.vistavial.ports.TrafficSource.FeedStatus;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Descargas periódicas de todas las fuentes contra un servidor HTTP local que sirve los documentos de prueba. */
class TrafficFeedsTest {

    private HttpServer server;
    private String base;
    /** Peticiones recibidas por documento. */
    private final Map<String, AtomicInteger> requests = new ConcurrentHashMap<>();
    private TrafficFeeds feeds;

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
                byte[] body = in.readAllBytes();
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
        config.setProperty("sct.incidents.url", base + "sct_incidents.xml");
        config.setProperty("euskadi.url", base + "euskadi_cameras");
        config.setProperty("euskadi.incidents.url", base + "euskadi_incidents.xml");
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
}
