/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.dgt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.Deque;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Pruebas de las descargas condicionales contra un servidor HTTP local. */
class HttpFetcherTest {

    private HttpServer server;
    private String url;
    /** Cabecera {@code Last-Modified} que enviará el servidor en la próxima respuesta 200 ({@code null}: ninguna). */
    private final AtomicReference<String> lastModified = new AtomicReference<>("Mon, 30 Nov 2026 22:01:09 GMT");
    /** Cabecera {@code If-Modified-Since} recibida en la última petición. */
    private final AtomicReference<String> received = new AtomicReference<>();
    /**
     * Respuestas de error que dará {@code /flaky}, en orden: código de estado y, opcionalmente, la cabecera
     * {@code Retry-After}.
     * Cuando se acaban responde 200 con el contenido {@code {7}}.
     */
    private final Deque<String[]> errors = new ConcurrentLinkedDeque<>();
    /** Peticiones recibidas en {@code /flaky}. */
    private final AtomicInteger requests = new AtomicInteger();
    /** Libera las respuestas colgadas de {@code /stall.xml} al terminar cada prueba. */
    private final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
    /** Peticiones que han recibido las cabeceras de {@code /stall.xml}. */
    private final AtomicInteger stalled = new AtomicInteger();
    /** Atiende las peticiones en paralelo: dos respuestas colgadas no se esperan una a otra. */
    private final java.util.concurrent.ExecutorService handlers = java.util.concurrent.Executors.newCachedThreadPool();
    /** Cliente de las pruebas de {@code /flaky}. */
    private final HttpFetcher fetcher = new HttpFetcher();

    /** Arranca un servidor que responde 304 si la imagen no cambió y 200 con la imagen en otro caso. */
    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(handlers);
        server.createContext("/img.jpg", exchange -> {
            String since = exchange.getRequestHeaders().getFirst("If-Modified-Since");
            received.set(since);
            String current = lastModified.get();
            if (since != null && since.equals(current)) {
                exchange.sendResponseHeaders(304, -1);
            } else {
                if (current != null) {
                    exchange.getResponseHeaders().add("Last-Modified", current);
                }
                byte[] body = {1, 2, 3};
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        server.createContext("/feed.xml", exchange -> {
            byte[] xml = "<d2:payload>datos</d2:payload>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            String accepts = exchange.getRequestHeaders().getFirst("Accept-Encoding");
            if (accepts != null && accepts.contains("gzip")) {
                var packed = new java.io.ByteArrayOutputStream();
                try (var gzip = new java.util.zip.GZIPOutputStream(packed)) {
                    gzip.write(xml);
                }
                xml = packed.toByteArray();
                exchange.getResponseHeaders().add("Content-Encoding", "gzip");
            }
            exchange.sendResponseHeaders(200, xml.length);
            exchange.getResponseBody().write(xml);
            exchange.close();
        });
        server.createContext("/stall.xml", exchange -> {
            exchange.sendResponseHeaders(200, 0); // Longitud desconocida: el cliente espera más datos.
            exchange.getResponseBody().write("<d2:payload>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            exchange.getResponseBody().flush();
            stalled.incrementAndGet();
            try {
                release.await(30, java.util.concurrent.TimeUnit.SECONDS); // Colgado a mitad del cuerpo.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        server.createContext("/flaky", exchange -> {
            requests.incrementAndGet();
            String[] error = errors.poll();
            if (error == null) {
                exchange.sendResponseHeaders(200, 1);
                exchange.getResponseBody().write(7);
            } else {
                if (error.length > 1) {
                    exchange.getResponseHeaders().add("Retry-After", error[1]);
                }
                exchange.sendResponseHeaders(Integer.parseInt(error[0]), -1);
            }
            exchange.close();
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/img.jpg";
    }

    /** Detiene el servidor. */
    @AfterEach
    void stop() {
        release.countDown();
        server.stop(0);
        handlers.shutdownNow();
    }

    /** Las publicaciones se piden comprimidas y se entregan ya descomprimidas; si no vienen en gzip, tal cual. */
    @Test
    void downloadsFeedsCompressed() throws Exception {
        String feed = url.replace("/img.jpg", "/feed.xml");
        try (var in = new HttpFetcher().get(feed)) {
            assertEquals("<d2:payload>datos</d2:payload>",
                    new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        var plain = new java.io.ByteArrayInputStream(new byte[] {1, 2});
        assertTrue(HttpFetcher.decoded("", plain) == plain, "Sin Content-Encoding se lee tal cual");
        assertThrows(java.io.IOException.class,
                () -> HttpFetcher.decoded("gzip", new java.io.ByteArrayInputStream(new byte[] {1, 2})),
                "Un gzip anunciado que no lo es se trata como error de la fuente");
    }

    /**
     * Un servidor que se cuelga a mitad del cuerpo no bloquea la descarga para siempre: la lectura falla al
     * vencer el plazo y el hilo queda listo para la siguiente (sin la interrupción con la que se cortó la
     * espera).
     */
    @Test
    void abandonsBodiesThatStopArriving() {
        var http = new HttpFetcher(java.time.Duration.ofMillis(300));
        String stalled = url.replace("/img.jpg", "/stall.xml");
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(10), () -> {
            try (var in = http.get(stalled)) {
                assertThrows(java.io.IOException.class, in::readAllBytes);
            }
            assertThrows(java.io.IOException.class, () -> http.getIfChanged(stalled, null, null, 1000));
        });
        assertEquals(2, this.stalled.get(), "Las dos fallan por el cuerpo, no por esperar las cabeceras");
        assertFalse(Thread.currentThread().isInterrupted(), "El hilo no se queda interrumpido");
    }

    /** «Retry-After» se entiende en segundos y como fecha HTTP; si falta o no se entiende, 2 s. */
    @Test
    void understandsRetryAfterInBothFormats() {
        var now = java.time.Instant.parse("2026-12-02T10:00:00Z");
        assertEquals(120, HttpFetcher.retryAfterSeconds("120", now));
        assertEquals(90, HttpFetcher.retryAfterSeconds("Wed, 02 Dec 2026 10:01:30 GMT", now));
        assertEquals(2, HttpFetcher.retryAfterSeconds(null, now));
        assertEquals(2, HttpFetcher.retryAfterSeconds("pronto", now));
    }

    /** Un 304 conserva los validadores anteriores; un 200 sin cabeceras no los hereda. */
    @Test
    void keepsValidatorsOnlyWhenTheContentDidNotChange() throws Exception {
        var http = new HttpFetcher();
        var first = http.getIfChanged(url, null, null, 1000);
        assertArrayEquals(new byte[] {1, 2, 3}, first.body());
        assertEquals("Mon, 30 Nov 2026 22:01:09 GMT", first.lastModified());

        var unchanged = http.getIfChanged(url, first.lastModified(), null, 1000);
        assertTrue(unchanged.unchanged(), "304: sin contenido");
        assertEquals(first.lastModified(), received.get(), "Se envía la fecha de la versión que ya se tiene");
        assertEquals(first.lastModified(), unchanged.lastModified(), "El 304 conserva el validador");

        lastModified.set(null); // Nueva versión servida sin «Last-Modified».
        var changed = http.getIfChanged(url, first.lastModified(), null, 1000);
        assertArrayEquals(new byte[] {1, 2, 3}, changed.body());
        assertNull(changed.lastModified(), "Un 200 no hereda la fecha de la petición anterior");
    }

    /** Descarga {@code /flaky} y devuelve su contenido. */
    private byte[] flaky() throws Exception {
        try (var in = fetcher.get(url.replace("/img.jpg", "/flaky"))) {
            return in.readAllBytes();
        }
    }

    /** Un 4xx es definitivo: se informa con su código sin repetir la petición. */
    @Test
    void rejectsClientErrorsWithoutRetrying() {
        errors.add(new String[] {"404"});
        var failure = assertThrows(HttpFetcher.HttpStatusException.class, this::flaky);
        assertEquals(404, failure.status());
        assertEquals(1, requests.get(), "Sin reintentos");
    }

    /** Un 5xx se reintenta (tras 1 s) y, si el servidor se recupera, se entrega el contenido. */
    @Test
    void retriesServerErrors() throws Exception {
        errors.add(new String[] {"503"});
        assertArrayEquals(new byte[] {7}, flaky());
        assertEquals(2, requests.get());
    }

    /** Un 429 que pide esperar poco se respeta y se reintenta (tarda unos 2 s: la espera pedida y la pausa). */
    @Test
    void waitsWhenTheServerAsksForAShortPause() throws Exception {
        errors.add(new String[] {"429", "0"});
        assertArrayEquals(new byte[] {7}, flaky());
        assertEquals(2, requests.get());
    }

    /** Un 429 que pide esperar más de 30 s no retiene el hilo: falla al momento, sin reintentar. */
    @Test
    void doesNotWaitLongWhenRateLimited() {
        errors.add(new String[] {"429", "3600"});
        long start = System.nanoTime();
        var failure = assertThrows(HttpFetcher.HttpStatusException.class, this::flaky);
        assertEquals(429, failure.status());
        assertEquals(1, requests.get(), "Sin reintentos");
        assertTrue(System.nanoTime() - start < 1_000_000_000L, "Sin esperar el segundo mínimo entre intentos");
    }

    /** El cortafuegos de Open Data Euskadi rechaza los agentes que contienen «bot». */
    @Test
    void identifiesItselfWithoutTheWordBot() {
        assertFalse(HttpFetcher.USER_AGENT.toLowerCase(java.util.Locale.ROOT).contains("bot"), HttpFetcher.USER_AGENT);
    }

    /** Un gzip diminuto que se expande sin fin se corta al llegar al límite, sin agotar la memoria. */
    @Test
    void stopsReadingAFeedThatNeverEnds() throws Exception {
        var packed = new java.io.ByteArrayOutputStream();
        try (var gzip = new java.util.zip.GZIPOutputStream(packed)) {
            byte[] zeros = new byte[1_000_000];
            for (long sent = 0; sent <= HttpFetcher.MAX_FEED_BYTES; sent += zeros.length) {
                gzip.write(zeros);
            }
        }
        server.createContext("/bomb.xml", exchange -> {
            exchange.getResponseHeaders().add("Content-Encoding", "gzip");
            exchange.sendResponseHeaders(200, packed.size());
            exchange.getResponseBody().write(packed.toByteArray());
            exchange.close();
        });
        try (var in = fetcher.get(url.replace("/img.jpg", "/bomb.xml"))) {
            var error = assertThrows(java.io.IOException.class,
                    () -> in.transferTo(java.io.OutputStream.nullOutputStream()));
            assertEquals("Contenido demasiado grande", error.getMessage());
        }
        try (var in = new HttpFetcher.LimitedStream(new java.io.ByteArrayInputStream(new byte[3]), 2)) {
            assertEquals(0, in.read());
            assertEquals(0, in.read());
            assertThrows(java.io.IOException.class, in::read, "También leyendo byte a byte");
        }
    }

    /**
     * Sigue las redirecciones del mismo servidor, pero no las que llevan a otro desconocido ni las infinitas.
     */
    @Test
    void followsOnlySafeRedirects() throws Exception {
        var target = new AtomicReference<>("/img.jpg");
        server.createContext("/hop", exchange -> {
            exchange.getResponseHeaders().add("Location", target.get());
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        String hop = url.replace("/img.jpg", "/hop");
        assertArrayEquals(new byte[] {1, 2, 3}, fetcher.getIfChanged(hop, null, null, 100).body());
        for (String unsafe : java.util.List.of(url.replace("127.0.0.1", "localhost"), "/hop", "http://[mal", "")) {
            target.set(unsafe);
            assertThrows(java.io.IOException.class, () -> fetcher.getIfChanged(hop, null, null, 100), unsafe);
        }
    }

    /** Destinos admitidos de una redirección: el mismo servidor u otro conocido, sin perder el cifrado. */
    @Test
    void checksWhereARedirectLeads() {
        var from = java.net.URI.create("https://www.trafikoa.eus/a.jpg");
        assertEquals("https://www.trafikoa.euskadi.eus/a.jpg",
                String.valueOf(HttpFetcher.redirect(from, "https://www.trafikoa.euskadi.eus/a.jpg")));
        assertEquals("https://www.trafikoa.eus/b.jpg", String.valueOf(HttpFetcher.redirect(from, "/b.jpg")));
        for (String unsafe : new String[] {null, "http://www.trafikoa.eus/a.jpg", "https://192.168.1.1/",
                "https://example.com/a.jpg", "ftp://www.trafikoa.eus/a.jpg", "file:///c:/a.jpg"}) {
            assertNull(HttpFetcher.redirect(from, unsafe), unsafe);
        }
    }
}
