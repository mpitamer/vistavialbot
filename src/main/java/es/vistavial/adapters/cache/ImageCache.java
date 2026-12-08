/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.cache;

import es.vistavial.adapters.dgt.HttpFetcher;
import es.vistavial.domain.Camera;
import es.vistavial.ports.ImageProvider;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import javax.imageio.ImageIO;

/**
 * Descarga las imágenes de las cámaras y las guarda en una caché LRU de tamaño máximo.
 *
 * <p>Objetivo: mostrar siempre la imagen más reciente que publica la DGT sin saturar sus servidores.
 *
 * <ul>
 *   <li>Durante {@code freshSeconds} (10 s por defecto) una imagen se reutiliza sin preguntar al servidor. Basta para
 *       que muchos usuarios que piden la misma cámara a la vez provoquen una sola petición.</li>
 *   <li>Pasado ese tiempo no se vuelve a descargar: se pregunta al servidor si ha cambiado ({@code If-Modified-Since}
 *       e {@code If-None-Match}). Si no ha cambiado responde 304, sin imagen, y lo atiende la red de distribución de
 *       la DGT; solo cuando hay una imagen nueva se descarga.</li>
 *   <li>El botón «Actualizar» siempre pregunta al servidor (como mucho una vez cada 3 s por cámara).</li>
 *   <li>Si el servidor falla, se sigue mostrando la última imagen durante 10 min; el pie de foto indica su hora real.</li>
 *   <li>Nunca se retrocede: si el servidor entrega una imagen anterior a la guardada (ocurre con su red de
 *       distribución), se sigue mostrando la más reciente.</li>
 * </ul>
 *
 * <p>Las imágenes se validan (formato legible y no completamente negras) y se convierten a JPEG si llegan en otro
 * formato. Una imagen que no cambia conserva el mismo array de bytes, de modo que Telegram la reenvía sin subirla.
 */
public final class ImageCache implements ImageProvider {

    /** Segundos por defecto durante los que una imagen se reutiliza sin preguntar al servidor. */
    public static final int DEFAULT_FRESH_SECONDS = 10;
    /** Intervalo mínimo entre comprobaciones de una misma cámara al pulsar «Actualizar» varias veces seguidas. */
    static final long MIN_REFRESH_MILLIS = 3_000;
    /** Tiempo durante el que se sigue mostrando la última imagen si el servidor falla. */
    static final long STALE_ON_ERROR_MILLIS = 10 * 60_000;
    /** Antigüedad máxima de una imagen que se conserva frente a copias anteriores servidas por la DGT. */
    static final long MAX_HOLD_MILLIS = 15 * 60_000;
    /** Tamaño máximo admitido de una imagen. */
    private static final int MAX_IMAGE_BYTES = 5_000_000;
    /** Píxeles máximos de una imagen (unos 80 MB al decodificarla); las cámaras de tráfico rondan los 0,3 Mpx. */
    static final long MAX_PIXELS = 20_000_000;
    /** Memoria máxima de la caché (suficiente para todas las cámaras de la DGT). */
    private static final long MAX_CACHE_BYTES = 48_000_000;

    /**
     * Imagen en caché, con los datos para preguntar al servidor si ha cambiado.
     *
     * @param snapshot     imagen ya validada
     * @param digest       huella SHA-256 de los bytes recibidos, para reconocer una imagen idéntica aunque el
     *                     servidor la envíe completa
     * @param lastModified validador {@code Last-Modified} de la última respuesta, o {@code null}
     * @param etag         validador {@code ETag} de la última respuesta, o {@code null}
     * @param checkedAt    última comprobación correcta con el servidor (milisegundos)
     */
    private record Entry(Snapshot snapshot, byte[] digest, String lastModified, String etag, long checkedAt) {
    }

    /** Entradas por identificador de cámara, en orden de uso (LRU). Protegido por {@code this}. */
    private final Map<String, Entry> entries = new LinkedHashMap<>(64, 0.75f, true);
    /** Cerrojos por grupo de cámaras: serializan las descargas de una misma cámara sin bloquear las demás. */
    private final Object[] locks = new Object[64];
    /** Cliente HTTP de las descargas de imágenes. */
    private final HttpFetcher http;
    /** Tiempo durante el que una imagen se sirve sin volver a comprobarla, en milisegundos. */
    private final long freshMillis;
    /** Reloj en milisegundos (simulado en las pruebas). */
    private final LongSupplier clock;
    /** Bytes ocupados por las imágenes de la caché. Protegido por {@code this}. */
    private long bytes;

    /**
     * Crea la caché con el reloj del sistema.
     *
     * @param http         cliente HTTP con el que se descargan las imágenes
     * @param freshSeconds segundos durante los que una imagen se reutiliza sin preguntar al servidor
     */
    public ImageCache(HttpFetcher http, int freshSeconds) {
        this(http, freshSeconds, System::currentTimeMillis);
    }

    /**
     * Crea la caché con un reloj propio (milisegundos), para poder simular el paso del tiempo en las pruebas.
     *
     * @param http cliente HTTP
     * @param freshSeconds segundos durante los que una imagen se sirve sin volver a comprobarla
     * @param clock reloj en milisegundos
     */
    ImageCache(HttpFetcher http, int freshSeconds, LongSupplier clock) {
        this.http = http;
        this.freshMillis = freshSeconds * 1000L;
        this.clock = clock;
        Arrays.setAll(locks, i -> new Object());
    }

    @Override
    public boolean isFresh(Camera camera) {
        Entry cached;
        synchronized (this) {
            cached = entries.get(camera.id());
        }
        return cached != null && clock.getAsLong() - cached.checkedAt < freshMillis;
    }

    @Override
    public synchronized int cached() {
        return entries.size();
    }

    @Override
    public Snapshot image(Camera camera) throws IOException, InterruptedException {
        return image(camera, false);
    }

    @Override
    public Snapshot image(Camera camera, boolean refresh) throws IOException, InterruptedException {
        // Un cerrojo por grupo de cámaras: dos usuarios que piden la misma imagen provocan una sola petición.
        synchronized (locks[Math.floorMod(camera.id().hashCode(), locks.length)]) {
            Entry cached;
            synchronized (this) {
                cached = entries.get(camera.id());
            }
            long now = clock.getAsLong();
            long age = cached == null ? Long.MAX_VALUE : now - cached.checkedAt;
            if (age < (refresh ? Math.min(MIN_REFRESH_MILLIS, freshMillis) : freshMillis)) {
                return cached.snapshot;
            }
            try {
                return revalidate(camera, cached, now);
            } catch (IOException e) {
                if (cached != null && age < STALE_ON_ERROR_MILLIS) {
                    // Misma imagen (mismo array, para reenviarla sin subirla), marcada como respaldo para que el pie
                    // de foto indique que no se ha podido actualizar.
                    return new Snapshot(cached.snapshot.jpeg(), cached.snapshot.capturedAt(), true);
                }
                throw e;
            }
        }
    }

    /**
     * Pide la imagen al servidor de la cámara, condicionada a la copia en caché si la hay, y guarda el resultado.
     *
     * @param camera cámara
     * @param cached copia en caché, o {@code null}
     * @param now instante de la consulta, en milisegundos
     * @return la imagen vigente: la nueva o, si no ha cambiado o la recibida es anterior, la de la caché
     * @throws IOException si falla la descarga o la imagen no es válida
     * @throws InterruptedException si se interrumpe la espera
     */
    private Snapshot revalidate(Camera camera, Entry cached, long now) throws IOException, InterruptedException {
        var response = http.getIfChanged(camera.imageUrl(), cached == null ? null : cached.lastModified,
                cached == null ? null : cached.etag, MAX_IMAGE_BYTES);
        if (response.unchanged()) {
            if (cached == null) {
                throw new IOException("Respuesta 304 sin imagen previa");
            }
            // 304: la imagen no ha cambiado; se conserva el mismo array (y su file_id en Telegram).
            store(camera.id(), new Entry(cached.snapshot, cached.digest, response.lastModified(),
                    response.etag(), now));
            return cached.snapshot;
        }
        if (cached != null && isOlder(response.lastModified(), cached.snapshot.capturedAt(), now)) {
            // La red de distribución de la DGT a veces sirve, desde otro nodo, una copia anterior a la que ya
            // se tiene. Se conserva la más reciente (con sus validadores) en lugar de retroceder.
            store(camera.id(), new Entry(cached.snapshot, cached.digest, cached.lastModified, cached.etag,
                    now));
            return cached.snapshot;
        }
        // 200: se decide por el contenido, nunca por la fecha. Dos imágenes distintas pueden compartir
        // «Last-Modified» (precisión de segundos) y una respuesta puede llegar sin cabeceras.
        byte[] digest = sha256(response.body());
        Snapshot snapshot = cached != null && Arrays.equals(digest, cached.digest)
                ? cached.snapshot
                : decode(response.body(), response.lastModified());
        store(camera.id(), new Entry(snapshot, digest, response.lastModified(), response.etag(), now));
        return snapshot;
    }

    /**
     * Valida una imagen descargada y la convierte en {@link Snapshot}.
     *
     * @param raw          bytes recibidos del servidor
     * @param lastModified cabecera {@code Last-Modified}, de la que se obtiene la hora real de la imagen
     * @return la imagen en JPEG con su hora de captura
     * @throws IOException si el formato no es legible o la imagen es completamente negra (cámara sin señal)
     */
    private static Snapshot decode(byte[] raw, String lastModified) throws IOException {
        Instant captured = lastModified == null ? null : httpDate(lastModified);
        BufferedImage picture = readLimited(raw);
        if (isBlank(picture)) {
            throw new IOException("Imagen vacía (negra)");
        }
        boolean jpeg = raw.length > 2 && raw[0] == (byte) 0xFF && raw[1] == (byte) 0xD8;
        return new Snapshot(jpeg ? raw : toJpeg(picture), captured);
    }

    /**
     * Decodifica una imagen comprobando antes sus dimensiones: un archivo pequeño puede declarar una imagen enorme que,
     * al decodificarla, ocuparía cientos de megabytes de memoria.
     *
     * @param raw bytes recibidos
     * @return la imagen decodificada
     * @throws IOException si el formato no se reconoce o la imagen supera {@link #MAX_PIXELS}
     */
    private static BufferedImage readLimited(byte[] raw) throws IOException {
        try (var in = ImageIO.createImageInputStream(new ByteArrayInputStream(raw))) {
            var readers = in == null ? null : ImageIO.getImageReaders(in);
            if (readers == null || !readers.hasNext()) {
                throw new IOException("Formato de imagen no reconocido");
            }
            var reader = readers.next();
            try {
                reader.setInput(in, true, true);
                if ((long) reader.getWidth(0) * reader.getHeight(0) > MAX_PIXELS) {
                    throw new IOException("Imagen demasiado grande");
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        }
    }

    /**
     * Huella SHA-256 de unos bytes.
     *
     * @param data bytes
     * @return la huella
     */
    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 no disponible", e); // Obligatorio en toda JVM.
        }
    }

    /**
     * Indica si una respuesta trae una imagen anterior a la que ya se muestra y debe descartarse.
     *
     * <p>Solo se descarta mientras la imagen guardada tenga menos de {@link #MAX_HOLD_MILLIS}: si la cámara cambiara
     * de reloj o se reiniciara con fechas anteriores, a partir de ahí se vuelve a aceptar lo que publique el servidor y
     * la cámara no se queda congelada.
     *
     * @param lastModified cabecera {@code Last-Modified} de la respuesta, o {@code null}
     * @param shown        hora de la imagen guardada, o {@code null}
     * @param now          instante actual (milisegundos)
     * @return {@code true} si la respuesta es anterior a la imagen guardada y esta aún es reciente
     */
    static boolean isOlder(String lastModified, Instant shown, long now) {
        Instant received = lastModified == null ? null : httpDate(lastModified);
        return received != null && shown != null && received.isBefore(shown)
                && shown.toEpochMilli() > now - MAX_HOLD_MILLIS;
    }

    /**
     * Interpreta una fecha HTTP (RFC 1123); devuelve {@code null} si no es válida.
     *
     * @param value valor de la cabecera
     * @return el instante, o {@code null}
     */
    private static Instant httpDate(String value) {
        try {
            return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * {@code true} si ningún píxel de una muestra de 32×32 supera un brillo mínimo.
     *
     * @param picture imagen decodificada
     * @return {@code true} si es completamente oscura (cámara sin señal)
     */
    static boolean isBlank(BufferedImage picture) {
        int stepY = Math.max(1, picture.getHeight() / 32);
        int stepX = Math.max(1, picture.getWidth() / 32);
        for (int y = 0; y < picture.getHeight(); y += stepY) {
            for (int x = 0; x < picture.getWidth(); x += stepX) {
                int rgb = picture.getRGB(x, y);
                if (((rgb >> 16) & 0xFF) + ((rgb >> 8) & 0xFF) + (rgb & 0xFF) > 40) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Recodifica en JPEG una imagen recibida en otro formato (PNG, GIF…), que es el que admite Telegram como foto.
     *
     * @param picture imagen decodificada
     * @return la imagen en JPEG
     * @throws IOException si no se puede codificar
     */
    private static byte[] toJpeg(BufferedImage picture) throws IOException {
        var rgb = new BufferedImage(picture.getWidth(), picture.getHeight(), BufferedImage.TYPE_INT_RGB);
        var graphics = rgb.createGraphics();
        try {
            graphics.drawImage(picture, 0, 0, null);
        } finally {
            graphics.dispose();
        }
        var out = new ByteArrayOutputStream();
        ImageIO.write(rgb, "jpg", out);
        return out.toByteArray();
    }

    /**
     * Guarda o sustituye una entrada y descarta las menos usadas recientemente si se supera el tamaño máximo.
     *
     * <p>El tamaño solo cambia cuando cambia la imagen: una revalidación sin cambios conserva el mismo array.
     *
     * @param id identificador de la cámara
     * @param entry entrada nueva
     */
    private synchronized void store(String id, Entry entry) {
        Entry previous = entries.put(id, entry);
        if (previous == null || previous.snapshot != entry.snapshot) {
            bytes += entry.snapshot.jpeg().length - (previous == null ? 0 : previous.snapshot.jpeg().length);
        }
        Iterator<Entry> oldest = entries.values().iterator();
        while (bytes > MAX_CACHE_BYTES && oldest.hasNext()) {
            bytes -= oldest.next().snapshot.jpeg().length;
            oldest.remove();
        }
    }
}
