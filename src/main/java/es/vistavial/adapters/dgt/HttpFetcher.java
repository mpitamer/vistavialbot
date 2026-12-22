/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.dgt;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

/**
 * Cliente HTTP para descargar datos públicos, con tiempos de espera y reintentos con espera exponencial.
 *
 * <p>Reintenta los errores de red, los 5xx y los 429 (respetando {@code Retry-After}, en segundos o como
 * fecha HTTP); los 4xx restantes se consideran definitivos.
 * Si el servidor pide esperar más de {@link #MAX_RETRY_WAIT_SECONDS}, no se espera reteniendo el hilo: se
 * informa del error y la descarga se repite en su próxima programación.
 */
public class HttpFetcher {

    /**
     * Identificación del programa en las peticiones, para que los servidores públicos puedan reconocer su
     * tráfico.
     * No debe contener «bot»: el cortafuegos de Open Data Euskadi responde 404 a cualquier agente que lo
     * incluya.
     * La versión es la del manifiesto del jar, o «dev» al ejecutar desde las clases compiladas.
     */
    public static final String USER_AGENT = "VistaVial/"
            + Objects.requireNonNullElse(HttpFetcher.class.getPackage().getImplementationVersion(), "dev");
    /** Intentos por petición ante errores de red o del servidor. */
    private static final int ATTEMPTS = 3;
    /** Redirecciones seguidas que se admiten en una petición. */
    private static final int MAX_REDIRECTS = 5;
    /**
     * Tamaño máximo de una publicación ya descomprimida: la mayor ocupa unos 5 MB.
     * Un gzip de unos cientos de KB puede contener gigabytes y agotar la memoria.
     */
    static final long MAX_FEED_BYTES = 32_000_000;

    /** Cliente HTTP compartido por todas las descargas. */
    private final HttpClient client;
    /** Tiempo máximo de cada petición. */
    private final Duration timeout;

    /** Cliente con un tiempo máximo de 30 s por petición. */
    public HttpFetcher() {
        this(Duration.ofSeconds(30));
    }

    /**
     * Cliente con el tiempo máximo indicado por petición; solo sigue redirecciones a servidores conocidos
     * ({@link #redirect}) y confía, además de en las autoridades de Java, en la de los servidores del
     * Gobierno
     * Vasco (véase {@link ExtraTrust}).
     *
     * @param timeout tiempo máximo de cada petición
     */
    public HttpFetcher(Duration timeout) {
        this.timeout = timeout;
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .followRedirects(HttpClient.Redirect.NEVER)
                .sslContext(ExtraTrust.context())
                .build();
    }

    /**
     * Resultado de una descarga condicional.
     *
     * @param body         contenido, o {@code null} si el servidor respondió 304 (no ha cambiado)
     * @param lastModified cabecera {@code Last-Modified}, o {@code null}
     * @param etag         cabecera {@code ETag}, o {@code null}
     */
    public record Conditional(byte[] body, String lastModified, String etag) {
        /**
         * {@code true} si el servidor respondió 304: el contenido no ha cambiado.
         *
         * @return {@code true} si no ha cambiado
         */
        public boolean unchanged() {
            return body == null;
        }
    }

    /**
     * Descarga {@code url} y devuelve su contenido como flujo; el llamante debe cerrarlo.
     *
     * <p>Pide el contenido comprimido ({@code Accept-Encoding: gzip}) y lo descomprime al leerlo.
     * Las publicaciones DATEX II son XML muy repetitivo: el parte de incidencias de la DGT ocupa unos 4 MB y
     * comprimido unos 150 KB, de modo que las fuentes que se descargan cada 3 minutos pasan de unos 5 GB
     * diarios a unos 140 MB.
     * Solo se descomprime si el servidor indica {@code Content-Encoding: gzip}; los que no comprimen se leen
     * tal cual.
     *
     * @param url dirección
     * @return el contenido, ya descomprimido; leerlo falla si supera {@link #MAX_FEED_BYTES}
     * @throws IOException si falla la red o el servidor responde con un error
     * @throws InterruptedException si se interrumpe la espera
     */
    public InputStream get(String url) throws IOException, InterruptedException {
        var response = send(HttpRequest.newBuilder(URI.create(url)).timeout(timeout).header("User-Agent", USER_AGENT)
                .header("Accept-Encoding", "gzip").GET().build());
        return new LimitedStream(decoded(response.headers().firstValue("Content-Encoding").orElse(""),
                guarded(response.body())), MAX_FEED_BYTES);
    }

    /** Flujo que falla si entrega más bytes de los admitidos. */
    static final class LimitedStream extends FilterInputStream {
        /** Bytes que todavía se admiten. */
        private long left;

        /**
         * Envuelve un flujo.
         *
         * @param in flujo original
         * @param limit bytes máximos
         */
        LimitedStream(InputStream in, long limit) {
            super(in);
            this.left = limit;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            count(b < 0 ? 0 : 1);
            return b;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int n = super.read(buffer, offset, length);
            count(n);
            return n;
        }

        /**
         * Descuenta los bytes leídos.
         *
         * @param n bytes leídos (negativo al final del flujo)
         * @throws IOException si se supera el límite
         */
        private void count(int n) throws IOException {
            left -= Math.max(0, n);
            if (left < 0) {
                throw new IOException("Contenido demasiado grande");
            }
        }
    }

    /**
     * Flujo descomprimido según la cabecera {@code Content-Encoding} de la respuesta.
     *
     * @param encoding valor de la cabecera (cadena vacía si no viene)
     * @param body cuerpo de la respuesta, tal como llega
     * @return el cuerpo descomprimido si viene en gzip; si no, el mismo flujo
     * @throws IOException si el servidor anuncia gzip pero el contenido no lo es (se cierra el cuerpo)
     */
    static InputStream decoded(String encoding, InputStream body) throws IOException {
        if (!encoding.strip().equalsIgnoreCase("gzip")) {
            return body;
        }
        try {
            return new GZIPInputStream(body, 64 * 1024);
        } catch (IOException e) {
            body.close();
            throw e;
        }
    }

    /**
     * Descarga {@code url} solo si ha cambiado desde la versión indicada por {@code lastModified} /
     * {@code etag}.
     * Si no ha cambiado, el servidor responde 304 sin enviar el contenido: comprobar si hay una imagen nueva
     * cuesta unos pocos bytes y, en la DGT, lo responde la red de distribución (CDN) sin llegar a sus
     * servidores.
     *
     * @param url dirección
     * @param lastModified cabecera {@code Last-Modified} de la versión que se tiene, o {@code null}
     * @param etag cabecera {@code ETag} de la versión que se tiene, o {@code null}
     * @param maxBytes tamaño máximo admitido del contenido
     * @return el contenido nuevo, o una respuesta sin cuerpo si no ha cambiado
     * @throws IOException si falla la red, el servidor responde con un error o el contenido supera
     * {@code maxBytes}
     * @throws InterruptedException si se interrumpe la espera
     */
    public Conditional getIfChanged(String url, String lastModified, String etag, int maxBytes)
            throws IOException, InterruptedException {
        var builder = HttpRequest.newBuilder(URI.create(url)).timeout(timeout).header("User-Agent", USER_AGENT);
        if (lastModified != null) {
            builder.header("If-Modified-Since", lastModified);
        }
        if (etag != null) {
            builder.header("If-None-Match", etag);
        }
        var response = send(builder.GET().build());
        try (var in = guarded(response.body())) {
            if (response.statusCode() == 304) {
                // Un 304 puede omitir los validadores: siguen valiendo los de la versión que ya se tiene.
                return new Conditional(null, response.headers().firstValue("Last-Modified").orElse(lastModified),
                        response.headers().firstValue("ETag").orElse(etag));
            }
            // Un 200 trae una versión nueva: solo valen sus propias cabeceras (nunca las de la petición
            // anterior).
            String modified = response.headers().firstValue("Last-Modified").orElse(null);
            String tag = response.headers().firstValue("ETag").orElse(null);
            byte[] body = in.readNBytes(maxBytes + 1);
            if (body.length > maxBytes) {
                throw new IOException("Contenido demasiado grande");
            }
            return new Conditional(body, modified, tag);
        }
    }

    /**
     * Envía con reintentos; devuelve las respuestas 200 y 304.
     *
     * @param request petición
     * @return la respuesta
     * @throws IOException si falla la red o el servidor responde con un error tras los reintentos
     * @throws InterruptedException si se interrumpe la espera
     */
    private HttpResponse<InputStream> send(HttpRequest request) throws IOException, InterruptedException {
        IOException last = null;
        long pause = 0;
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            // Tras el último intento no se espera: el error se informa enseguida.
            if (attempt > 0) {
                Thread.sleep(pause);
            }
            pause = 500L << (attempt + 1);
            try {
                var response = follow(request);
                int status = response.statusCode();
                if (status == 200 || status == 304) {
                    return response;
                }
                response.body().close();
                if (status == 429) {
                    long wait = retryAfterSeconds(response.headers().firstValue("Retry-After").orElse(null),
                            Instant.now());
                    if (wait > MAX_RETRY_WAIT_SECONDS) {
                        throw new HttpStatusException(status); // Se reintentará más tarde, sin bloquear.
                    }
                    pause = 1000L * Math.max(1, wait); // Lo que pide el servidor sustituye a la espera exponencial.
                } else if (status < 500) {
                    throw new HttpStatusException(status);
                }
                last = new HttpStatusException(status);
            } catch (HttpStatusException e) {
                throw e;
            } catch (IOException e) {
                last = e;
            }
        }
        throw last;
    }

    /**
     * Envía una petición y sigue sus redirecciones admitidas.
     *
     * @param request petición
     * @return la primera respuesta que no es una redirección
     * @throws IOException si falla la red o la redirección no se admite
     * @throws InterruptedException si se interrumpe la espera
     */
    private HttpResponse<InputStream> follow(HttpRequest request) throws IOException, InterruptedException {
        HttpRequest current = request;
        for (int hop = 0; ; hop++) {
            var response = client.send(current, HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            if (status < 300 || status >= 400 || status == 304) {
                return response;
            }
            response.body().close();
            URI next = redirect(current.uri(), response.headers().firstValue("Location").orElse(null));
            if (next == null || hop == MAX_REDIRECTS) {
                throw new HttpStatusException(status);
            }
            current = HttpRequest.newBuilder(request, (name, value) -> true).uri(next).build();
        }
    }

    /**
     * Destino de una redirección, si se admite: el mismo servidor u otro conocido ({@link TrustedHosts}), y
     * sin pasar
     * de {@code https} a {@code http}.
     * Un servidor manipulado podría redirigir al bot hacia la red local.
     *
     * @param from dirección pedida
     * @param location cabecera {@code Location}, o {@code null}
     * @return el destino, o {@code null} si no se admite
     */
    static URI redirect(URI from, String location) {
        if (location == null) {
            return null;
        }
        URI to;
        try {
            to = from.resolve(location.strip());
        } catch (IllegalArgumentException e) {
            return null;
        }
        boolean sameServer = from.getAuthority().equals(to.getAuthority());
        boolean web = "https".equalsIgnoreCase(to.getScheme())
                || "http".equalsIgnoreCase(to.getScheme()) && !"https".equalsIgnoreCase(from.getScheme());
        return web && (sameServer || TrustedHosts.allows(to)) ? to : null;
    }

    /**
     * Cuerpo de una respuesta con plazo de lectura: {@link HttpClient} solo limita la espera hasta las
     * cabeceras, y un servidor que se cuelga a mitad del contenido dejaría bloqueada la descarga (y su
     * fuente) indefinidamente.
     *
     * @param body cuerpo tal como lo entrega el cliente
     * @return el mismo cuerpo, que falla con {@link IOException} si no se termina de leer en
     * {@link #BODY_TIMEOUTS} veces el tiempo máximo de la petición
     */
    private InputStream guarded(InputStream body) {
        return new DeadlineStream(body, timeout.multipliedBy(BODY_TIMEOUTS));
    }

    /** Veces el tiempo máximo de la petición que se concede para leer el cuerpo completo. */
    private static final int BODY_TIMEOUTS = 2;

    /** Hilo que vigila los plazos de lectura de todas las descargas. */
    private static final ScheduledThreadPoolExecutor WATCHDOG = watchdog();

    /**
     * Crea el vigilante de plazos: un único hilo de fondo que no impide cerrar la aplicación y que descarta
     * los plazos cancelados en lugar de acumularlos hasta su vencimiento.
     *
     * @return el vigilante
     */
    private static ScheduledThreadPoolExecutor watchdog() {
        var executor = new ScheduledThreadPoolExecutor(1, task -> {
            var thread = new Thread(task, "http-plazos");
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    /**
     * Flujo que, si no se cierra antes del plazo, interrumpe al hilo que lo creó: la lectura bloqueada del
     * cuerpo de {@link HttpClient} responde a la interrupción con una {@link IOException}.
     * Al cerrarlo se borra esa interrupción, para que el hilo siga sirviendo a las descargas siguientes.
     * Debe leerlo el mismo hilo que hizo la petición.
     */
    private static final class DeadlineStream extends FilterInputStream {
        /** Hilo que lee el cuerpo y al que se interrumpe si vence el plazo. */
        private final Thread reader = Thread.currentThread();
        /** Interrupción programada para el vencimiento del plazo. */
        private final ScheduledFuture<?> alarm;
        /** {@code true} una vez cerrado: a partir de ahí el plazo ya no interrumpe. */
        private boolean closed;
        /** {@code true} si el plazo venció e interrumpió al lector. */
        private boolean fired;

        /**
         * Envuelve el cuerpo y programa su plazo.
         *
         * @param in cuerpo de la respuesta
         * @param limit tiempo máximo para leerlo y cerrarlo
         */
        DeadlineStream(InputStream in, Duration limit) {
            super(in);
            alarm = WATCHDOG.schedule(this::expire, limit.toMillis(), TimeUnit.MILLISECONDS);
        }

        /** Interrumpe al lector si el flujo sigue abierto al vencer el plazo. */
        private synchronized void expire() {
            if (!closed) {
                fired = true;
                reader.interrupt();
            }
        }

        @Override
        public void close() throws IOException {
            alarm.cancel(false);
            boolean interrupted;
            synchronized (this) {
                closed = true;
                interrupted = fired;
            }
            try {
                super.close();
            } finally {
                if (interrupted) {
                    Thread.interrupted(); // La interrupción era del plazo, no una petición de parada.
                }
            }
        }
    }

    /** Espera máxima que se acepta hacer dentro de una petición cuando el servidor responde 429. */
    static final long MAX_RETRY_WAIT_SECONDS = 30;

    /**
     * Segundos que pide esperar una cabecera {@code Retry-After}: un número de segundos o una fecha HTTP.
     * Si falta o no se entiende, 2 s.
     *
     * @param value valor de la cabecera; puede ser {@code null}
     * @param now instante actual, para las fechas
     * @return los segundos de espera (0 o más)
     */
    static long retryAfterSeconds(String value, Instant now) {
        if (value == null || value.isBlank()) {
            return 2;
        }
        try {
            return Math.max(0, Long.parseLong(value.strip()));
        } catch (NumberFormatException e) {
            try {
                var date = ZonedDateTime.parse(value.strip(),
                        DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                return Math.max(0, Duration.between(now, date).toSeconds());
            } catch (RuntimeException ignored) {
                return 2;
            }
        }
    }

    /** Respuesta HTTP de error (ni 200 ni 304). */
    public static final class HttpStatusException extends IOException {
        /** Código de estado HTTP recibido. */
        private final int status;

        /**
         * Crea la excepción para el código de estado HTTP recibido.
         *
         * @param status código de estado HTTP
         */
        public HttpStatusException(int status) {
            super("HTTP " + status);
            this.status = status;
        }

        /**
         * Código de estado HTTP recibido.
         *
         * @return el código de estado
         */
        public int status() {
            return status;
        }
    }
}
