/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.dgt;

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
import java.util.zip.GZIPInputStream;

/**
 * Cliente HTTP para descargar datos públicos, con tiempos de espera y reintentos con espera exponencial.
 *
 * <p>Reintenta los errores de red, los 5xx y los 429 (respetando {@code Retry-After}, en segundos o como fecha HTTP);
 * los 4xx restantes se consideran definitivos. Si el servidor pide esperar más de {@link #MAX_RETRY_WAIT_SECONDS}, no
 * se espera reteniendo el hilo: se informa del error y la descarga se repite en su próxima programación.
 */
public class HttpFetcher {

    /**
     * Identificación del programa en las peticiones, para que los servidores públicos puedan reconocer su tráfico. No
     * debe contener «bot»: el cortafuegos de Open Data Euskadi responde 404 a cualquier agente que lo incluya.
     */
    public static final String USER_AGENT = "VistaVial/1.7";
    /** Intentos por petición ante errores de red o del servidor. */
    private static final int ATTEMPTS = 3;

    /** Cliente HTTP compartido por todas las descargas. */
    private final HttpClient client;
    /** Tiempo máximo de cada petición. */
    private final Duration timeout;

    /** Cliente con un tiempo máximo de 30 s por petición. */
    public HttpFetcher() {
        this(Duration.ofSeconds(30));
    }

    /**
     * Cliente con el tiempo máximo indicado por petición; sigue las redirecciones normales y confía, además de en las
     * autoridades de Java, en la de los servidores del Gobierno Vasco (véase {@link ExtraTrust}).
     *
     * @param timeout tiempo máximo de cada petición
     */
    public HttpFetcher(Duration timeout) {
        this.timeout = timeout;
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .followRedirects(HttpClient.Redirect.NORMAL)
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
     * <p>Pide el contenido comprimido ({@code Accept-Encoding: gzip}) y lo descomprime al leerlo. Las publicaciones
     * DATEX II son XML muy repetitivo: el parte de incidencias de la DGT ocupa unos 4 MB y comprimido unos 150 KB, de
     * modo que las fuentes que se descargan cada 3 minutos pasan de unos 5 GB diarios a unos 140 MB. Solo se
     * descomprime si el servidor indica {@code Content-Encoding: gzip}; los que no comprimen se leen tal cual.
     *
     * @param url dirección
     * @return el contenido, ya descomprimido
     * @throws IOException si falla la red o el servidor responde con un error
     * @throws InterruptedException si se interrumpe la espera
     */
    public InputStream get(String url) throws IOException, InterruptedException {
        var response = send(HttpRequest.newBuilder(URI.create(url)).timeout(timeout).header("User-Agent", USER_AGENT)
                .header("Accept-Encoding", "gzip").GET().build());
        return decoded(response.headers().firstValue("Content-Encoding").orElse(""), response.body());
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
     * Descarga {@code url} solo si ha cambiado desde la versión indicada por {@code lastModified} / {@code etag}.
     * Si no ha cambiado, el servidor responde 304 sin enviar el contenido: comprobar si hay una imagen nueva cuesta
     * unos pocos bytes y, en la DGT, lo responde la red de distribución (CDN) sin llegar a sus servidores.
     *
     * @param url dirección
     * @param lastModified cabecera {@code Last-Modified} de la versión que se tiene, o {@code null}
     * @param etag cabecera {@code ETag} de la versión que se tiene, o {@code null}
     * @param maxBytes tamaño máximo admitido del contenido
     * @return el contenido nuevo, o una respuesta sin cuerpo si no ha cambiado
     * @throws IOException si falla la red, el servidor responde con un error o el contenido supera {@code maxBytes}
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
        try (var in = response.body()) {
            if (response.statusCode() == 304) {
                // Un 304 puede omitir los validadores: siguen valiendo los de la versión que ya se tiene.
                return new Conditional(null, response.headers().firstValue("Last-Modified").orElse(lastModified),
                        response.headers().firstValue("ETag").orElse(etag));
            }
            // Un 200 trae una versión nueva: solo valen sus propias cabeceras (nunca las de la petición anterior).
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
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            if (attempt > 0) {
                Thread.sleep(500L << attempt);
            }
            try {
                var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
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
                    Thread.sleep(1000L * Math.max(1, wait));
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

    /** Espera máxima que se acepta hacer dentro de una petición cuando el servidor responde 429. */
    static final long MAX_RETRY_WAIT_SECONDS = 30;

    /**
     * Segundos que pide esperar una cabecera {@code Retry-After}: un número de segundos o una fecha HTTP. Si falta o no
     * se entiende, 2 s.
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

    /** Respuesta HTTP distinta de 200. */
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
