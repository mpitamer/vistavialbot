/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.cache;

import static es.vistavial.TestData.camera;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import es.vistavial.adapters.dgt.HttpFetcher;
import es.vistavial.domain.Camera;
import es.vistavial.domain.Direction;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/** Pruebas de la caché de imágenes contra un servidor simulado. */
class ImageCacheTest {

    /** Servidor falso: publica una imagen con su {@code Last-Modified} y responde 304 si no ha cambiado. */
    private static final class FakeServer extends HttpFetcher {
        final List<String> requests = new ArrayList<>();
        String lastModified = "Mon, 30 Nov 2026 22:01:09 GMT";
        byte[] image = jpeg(Color.GRAY);
        boolean down;
        /** {@code false}: el servidor ignora las peticiones condicionales y responde siempre 200. */
        boolean conditional = true;
        /** {@code false}: las respuestas 200 llegan sin {@code Last-Modified}. */
        boolean headers = true;

        @Override
        public Conditional getIfChanged(String url, String since, String etag, int maxBytes) throws IOException {
            requests.add(since == null ? "GET" : "IF-MODIFIED-SINCE");
            if (down) {
                throw new IOException("Sin conexión");
            }
            if (conditional && lastModified.equals(since)) {
                return new Conditional(null, lastModified, null);
            }
            return new Conditional(image, headers ? lastModified : null, null);
        }
    }

    private final FakeServer server = new FakeServer();
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final ImageCache cache = new ImageCache(server, 10, now::get);
    private final Camera camera = camera("a", 10, Direction.UP);

    /** Imagen JPEG de 32×32 de un solo color. */
    private static byte[] jpeg(Color color) {
        var picture = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
        var g = picture.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, 32, 32);
        g.dispose();
        var out = new ByteArrayOutputStream();
        try {
            ImageIO.write(picture, "jpg", out);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    /** Reutiliza la imagen unos segundos y después solo pregunta si cambió; descarga solo cuando hay una nueva. */
    @Test
    void reusesAnImageForAFewSecondsThenAsksIfItChanged() throws Exception {
        var first = cache.image(camera);
        assertEquals(Instant.parse("2026-11-30T22:01:09Z"), first.capturedAt(), "Hora real de la imagen");
        now.addAndGet(9_000);
        assertSame(first, cache.image(camera), "Dentro de los 10 s no se pregunta al servidor");
        assertEquals(List.of("GET"), server.requests);

        now.addAndGet(2_000);
        assertSame(first.jpeg(), cache.image(camera).jpeg(), "Sin cambios: mismo array, se reenvía sin subirlo");
        assertEquals(List.of("GET", "IF-MODIFIED-SINCE"), server.requests, "Solo se pregunta si ha cambiado");

        server.lastModified = "Mon, 30 Nov 2026 22:04:09 GMT";
        server.image = jpeg(Color.WHITE);
        now.addAndGet(11_000);
        var updated = cache.image(camera);
        assertNotSame(first.jpeg(), updated.jpeg(), "Imagen nueva");
        assertEquals(Instant.parse("2026-11-30T22:04:09Z"), updated.capturedAt());
    }

    /** Una imagen está «al momento» solo mientras se serviría sin preguntar al servidor. */
    @Test
    void knowsWhenAnImageCanBeServedWithoutWaiting() throws Exception {
        assertFalse(cache.isFresh(camera), "Sin descargar todavía");
        cache.image(camera);
        assertTrue(cache.isFresh(camera));
        now.addAndGet(10_000);
        assertFalse(cache.isFresh(camera), "Pasados 10 s hay que preguntar al servidor");
        assertEquals(1, server.requests.size(), "Consultarlo no hace ninguna petición");
    }

    /** «Actualizar» comprueba siempre el servidor, sin repetir la consulta en pulsaciones seguidas. */
    @Test
    void refreshButtonAlwaysChecksTheServer() throws Exception {
        cache.image(camera);
        now.addAndGet(1_000);
        cache.image(camera, true);
        assertEquals(1, server.requests.size(), "Pulsaciones seguidas (menos de 3 s) no repiten la consulta");
        now.addAndGet(3_000);
        cache.image(camera, true);
        assertEquals(List.of("GET", "IF-MODIFIED-SINCE"), server.requests, "«Actualizar» no espera los 10 s");
    }

    /**
     * Ante un fallo puntual del servidor se muestra la última imagen; pasado un tiempo, la cámara deja de
     * estar disponible.
     */
    @Test
    void keepsShowingTheLastImageIfTheServerFailsForAWhile() throws Exception {
        var first = cache.image(camera);
        server.down = true;
        now.addAndGet(60_000);
        var fallback = cache.image(camera);
        assertSame(first.jpeg(), fallback.jpeg(), "Fallo puntual: la última imagen (el mismo array)");
        assertTrue(fallback.fallback(), "Marcada como respaldo, para indicarlo en el pie de foto");
        assertEquals(first.capturedAt(), fallback.capturedAt(), "Con su hora real");
        now.addAndGet(ImageCache.STALE_ON_ERROR_MILLIS);
        assertThrows(IOException.class, () -> cache.image(camera), "Pasados 10 min, la cámara no está disponible");
    }

    /**
     * Una imagen nueva se muestra aunque tenga la misma fecha que la anterior o llegue sin cabeceras; una
     * imagen idéntica recibida completa conserva el mismo array (para reenviarla en Telegram sin subirla).
     */
    @Test
    void decidesByContentWhenTheServerSendsTheWholeImage() throws Exception {
        server.conditional = false;
        var first = cache.image(camera);
        server.image = jpeg(Color.WHITE); // Imagen distinta con la misma fecha (precisión de segundos).
        now.addAndGet(11_000);
        var second = cache.image(camera);
        assertNotSame(first.jpeg(), second.jpeg(), "Misma fecha, contenido distinto: imagen nueva");

        server.headers = false; // Respuesta completa sin cabeceras y con la misma imagen.
        now.addAndGet(11_000);
        assertSame(second.jpeg(), cache.image(camera).jpeg(), "Mismo contenido: se reutiliza la misma imagen");

        server.image = jpeg(Color.DARK_GRAY);
        now.addAndGet(11_000);
        var fourth = cache.image(camera);
        assertNotSame(second.jpeg(), fourth.jpeg(), "Sin cabeceras no se hereda la fecha anterior");
        assertNull(fourth.capturedAt(), "Sin «Last-Modified» la hora de la imagen es desconocida");
    }

    /**
     * Si la red de distribución entrega una copia anterior a la imagen guardada, se sigue mostrando la más
     * reciente; las imágenes posteriores se aceptan con normalidad, y pasado un tiempo prudencial se acepta
     * lo que publique el servidor para que la cámara no se quede congelada.
     */
    @Test
    void neverGoesBackToAnOlderImage() throws Exception {
        now.set(Instant.parse("2026-11-30T22:06:00Z").toEpochMilli());
        server.lastModified = "Mon, 30 Nov 2026 22:04:09 GMT";
        server.image = jpeg(Color.WHITE);
        var newest = cache.image(camera);

        server.lastModified = "Mon, 30 Nov 2026 22:02:09 GMT"; // Copia anterior desde otro nodo.
        server.image = jpeg(Color.GRAY);
        now.addAndGet(11_000);
        var again = cache.image(camera);
        assertSame(newest.jpeg(), again.jpeg(), "No se retrocede a la imagen anterior");
        assertEquals(Instant.parse("2026-11-30T22:04:09Z"), again.capturedAt());

        server.lastModified = "Mon, 30 Nov 2026 22:06:09 GMT";
        server.image = jpeg(Color.DARK_GRAY);
        now.addAndGet(11_000);
        var later = cache.image(camera);
        assertNotSame(newest.jpeg(), later.jpeg(), "Una imagen posterior sí se muestra");
        assertEquals(Instant.parse("2026-11-30T22:06:09Z"), later.capturedAt());

        server.lastModified = "Mon, 30 Nov 2026 21:00:00 GMT"; // La cámara se reinicia con fechas anteriores.
        server.image = jpeg(Color.WHITE);
        now.set(Instant.parse("2026-11-30T22:06:09Z").toEpochMilli() + ImageCache.MAX_HOLD_MILLIS + 1);
        assertEquals(Instant.parse("2026-11-30T21:00:00Z"), cache.image(camera).capturedAt(),
                "Pasado el margen se acepta lo que publique el servidor");
    }

    /** Una imagen que declara dimensiones enormes se rechaza antes de decodificarla (no se reserva su memoria). */
    @Test
    void rejectsHugeImagesBeforeDecodingThem() throws Exception {
        // Cabecera PNG válida de 50.000 × 50.000 píxeles (2.500 Mpx), sin datos de imagen.
        var png = new java.io.ByteArrayOutputStream();
        png.write(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
        var ihdr = java.nio.ByteBuffer.allocate(17).put("IHDR".getBytes()).putInt(50_000).putInt(50_000)
                .put((byte) 8).put((byte) 2).put((byte) 0).put((byte) 0).put((byte) 0).array();
        var crc = new java.util.zip.CRC32();
        crc.update(ihdr);
        png.write(java.nio.ByteBuffer.allocate(4).putInt(13).array());
        png.write(ihdr);
        png.write(java.nio.ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
        server.image = png.toByteArray();
        var error = assertThrows(IOException.class, () -> cache.image(camera));
        assertEquals("Imagen demasiado grande", error.getMessage());
    }

    /** Una imagen completamente negra (cámara sin señal) no se muestra. */
    @Test
    void rejectsBlankImages() {
        server.image = jpeg(Color.BLACK);
        server.lastModified = "x";
        assertThrows(IOException.class, () -> cache.image(camera), "Imagen negra: cámara sin señal");
    }

    /**
     * Con la cámara caída, cada consulta no vuelve a intentar la descarga: se espera un poco antes del
     * siguiente
     * intento (3 s, y el doble cada vez que vuelve a fallar) y entretanto se sirve la última imagen como
     * respaldo.
     */
    @Test
    void waitsBeforeRetryingACameraThatFailed() throws Exception {
        cache.image(camera);
        now.addAndGet(11_000);
        server.down = true;
        for (int i = 0; i < 20; i++) {
            assertTrue(cache.image(camera).fallback());
        }
        assertEquals(2, server.requests.size(), "Un solo intento fallido en la espera");
        assertFalse(cache.isFresh(camera), "Un respaldo no cuenta como imagen al día");

        now.addAndGet(3_000);
        assertTrue(cache.image(camera).fallback());
        assertEquals(3, server.requests.size(), "Pasada la espera, se vuelve a intentar");
        now.addAndGet(3_000);
        cache.image(camera);
        assertEquals(3, server.requests.size(), "Tras otro fallo se espera el doble");

        server.down = false;
        now.addAndGet(3_000);
        assertFalse(cache.image(camera).fallback(), "Se recupera al volver la cámara");
        now.addAndGet(11_000);
        cache.image(camera);
        assertEquals(5, server.requests.size());
    }

    /**
     * Sin imagen previa, un fallo tampoco se repite en cada consulta: se avisa del error sin pedirla otra vez.
     */
    @Test
    void waitsBeforeRetryingACameraWithoutImage() throws Exception {
        server.down = true;
        for (int i = 0; i < 5; i++) {
            assertThrows(IOException.class, () -> cache.image(camera));
        }
        assertEquals(1, server.requests.size());
    }

    /** Aunque se pidan muchas cámaras a la vez, su servidor nunca recibe más de las descargas admitidas. */
    @Test
    void neverSaturatesACameraServer() throws Exception {
        var active = new java.util.concurrent.atomic.AtomicInteger();
        var peak = new java.util.concurrent.atomic.AtomicInteger();
        var full = new java.util.concurrent.CountDownLatch(ImageCache.MAX_DOWNLOADS_PER_HOST);
        byte[] picture = jpeg(Color.GRAY);
        var slow = new HttpFetcher() {
            @Override
            public Conditional getIfChanged(String url, String since, String etag, int maxBytes)
                    throws InterruptedException {
                peak.accumulateAndGet(active.incrementAndGet(), Math::max);
                full.countDown();
                full.await(10, java.util.concurrent.TimeUnit.SECONDS); // Hasta que se ocupan todos los turnos.
                Thread.sleep(5);
                active.decrementAndGet();
                return new Conditional(picture, null, null);
            }
        };
        var shared = new ImageCache(slow, 10, now::get);
        try (var users = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var images = new ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 100; i++) {
                var other = camera("c" + i, i, Direction.UP);
                images.add(users.submit(() -> shared.image(other)));
            }
            for (var image : images) {
                image.get(20, java.util.concurrent.TimeUnit.SECONDS);
            }
        }
        assertEquals(ImageCache.MAX_DOWNLOADS_PER_HOST, peak.get());
        assertEquals(100, shared.cached(), "Y todas acaban llegando");
    }
}
