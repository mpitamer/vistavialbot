/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import es.vistavial.ports.MessageGateway;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Cliente mínimo de la Bot API de Telegram sobre {@link HttpClient} del JDK.
 *
 * <p>Envía JSON o {@code multipart/form-data} (para subir imágenes), aplica {@code retry_after} ante el error 429 y
 * nunca incluye el token en los mensajes de error ni en los registros.
 */
public final class TelegramClient implements MessageGateway {

    /** Serializador JSON compartido. */
    public static final ObjectMapper JSON = new ObjectMapper();
    /** Identificación en las peticiones, con la versión del manifiesto del jar («dev» desde las clases compiladas). */
    private static final String USER_AGENT = "vistavialbot/"
            + Objects.requireNonNullElse(TelegramClient.class.getPackage().getImplementationVersion(), "dev");
    /** Reintentos tras un error 429 (demasiadas peticiones). */
    private static final int MAX_RATE_LIMIT_RETRIES = 3;
    /** Espera máxima tras un 429 que se hace dentro de una petición; si Telegram pide más, se informa del error. */
    static final int MAX_RETRY_WAIT_SECONDS = 60;
    /** Dirección base de la Bot API, con el token incluido (nunca se registra). */
    private final URI endpoint;
    /** Cliente HTTP compartido por todas las peticiones. */
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    /** Reparte los envíos para no superar el límite global aunque muchos usuarios pidan cosas a la vez. */
    private final SendLimiter sending = new SendLimiter(25, 30);

    /**
     * Crea el cliente para el bot del token indicado. El token forma parte de la URL y nunca se registra.
     *
     * @param token token del bot
     */
    public TelegramClient(String token) {
        this(URI.create("https://api.telegram.org/bot" + token + "/"));
    }

    /**
     * Crea el cliente contra otra dirección (servidor simulado en las pruebas).
     *
     * @param endpoint dirección base que sustituye a {@code https://api.telegram.org/bot<token>/}
     */
    TelegramClient(URI endpoint) {
        this.endpoint = endpoint;
    }

    /** Error devuelto por la Bot API. */
    public static final class TelegramException extends IOException {
        /** Código de error de la Bot API. */
        private final int code;
        /** Descripción del error. */
        private final String description;

        /**
         * Crea la excepción con el código y la descripción devueltos por Telegram.
         *
         * @param code código de error de la Bot API
         * @param description descripción del error
         */
        public TelegramException(int code, String description) {
            super("Telegram " + code + ": " + description);
            this.code = code;
            this.description = description == null ? "" : description;
        }

        /**
         * Código de error de la Bot API (400, 403, 409, 429…).
         *
         * @return el código
         */
        public int code() {
            return code;
        }

        /**
         * Descripción del error devuelta por Telegram.
         *
         * @return la descripción
         */
        public String description() {
            return description;
        }

        /**
         * Telegram rechaza editar un mensaje sin cambios; no es un error real.
         *
         * @return {@code true} si el error es «message is not modified»
         */
        public boolean notModified() {
            return description.contains("message is not modified");
        }
    }

    @Override
    public JsonNode call(String method, Map<String, Object> fields, Map<String, byte[]> uploads) throws Exception {
        sending.acquire(method, fields);
        HttpRequest request = uploads.isEmpty() ? json(method, fields) : multipart(method, fields, uploads);
        for (int attempt = 0; ; attempt++) {
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            JsonNode body = parse(response);
            if (body != null && body.path("ok").asBoolean()) {
                return body.path("result");
            }
            int code = body == null ? response.statusCode() : body.path("error_code").asInt(response.statusCode());
            long wait = retryWaitMillis(code, body, attempt);
            if (wait < 0) {
                throw new TelegramException(code, body == null ? "" : body.path("description").asText(""));
            }
            Thread.sleep(wait);
        }
    }

    /**
     * Interpreta el cuerpo JSON de una respuesta de la Bot API.
     *
     * @param response respuesta
     * @return el cuerpo, o {@code null} si llegó vacío
     * @throws TelegramException si el cuerpo no es JSON
     */
    private static JsonNode parse(HttpResponse<byte[]> response) throws TelegramException {
        try {
            return JSON.readTree(response.body());
        } catch (IOException e) {
            throw new TelegramException(response.statusCode(), "respuesta no válida");
        }
    }

    /**
     * Espera antes de repetir una petición rechazada: solo se repite si Telegram pide esperar (429), quedan intentos y
     * la espera es corta.
     *
     * @param code código de error
     * @param body cuerpo de la respuesta, o {@code null}
     * @param attempt intentos ya hechos, desde 0
     * @return la espera en milisegundos, o -1 si no se repite
     */
    private static long retryWaitMillis(int code, JsonNode body, int attempt) {
        if (code != 429 || attempt >= MAX_RATE_LIMIT_RETRIES) {
            return -1;
        }
        int wait = body == null ? 2 : body.at("/parameters/retry_after").asInt(2);
        if (wait > MAX_RETRY_WAIT_SECONDS) {
            // Una espera larga no se hace aquí (retendría el carril de un usuario): se informa del error y quien llamó
            // decide (las alertas, por ejemplo, se reintentan en la siguiente comprobación).
            return -1;
        }
        return 1000L * Math.max(1, wait);
    }

    /**
     * Petición base a un método de la Bot API con su tiempo máximo.
     *
     * @param method método de la Bot API
     * @param timeout tiempo máximo de la petición
     * @return la petición, sin cuerpo
     */
    private HttpRequest.Builder builder(String method, Duration timeout) {
        return HttpRequest.newBuilder(endpoint.resolve(method))
                .timeout(timeout)
                .header("User-Agent", USER_AGENT);
    }

    /**
     * Petición con los parámetros en JSON (todas salvo las que suben ficheros).
     *
     * @param method método de la Bot API
     * @param fields parámetros
     * @return la petición
     * @throws IOException si no se pueden serializar los parámetros
     */
    private HttpRequest json(String method, Map<String, Object> fields) throws IOException {
        // getUpdates mantiene la conexión abierta hasta su «timeout»; se deja margen.
        Duration timeout = Duration.ofSeconds(method.equals("getUpdates") ? 60 : 30);
        return builder(method, timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(fields)))
                .build();
    }

    /**
     * Petición {@code multipart/form-data} con los parámetros y los ficheros, referenciados como
     * {@code attach://nombre}.
     *
     * @param method método de la Bot API
     * @param fields parámetros
     * @param uploads ficheros por nombre
     * @return la petición
     * @throws IOException si no se pueden serializar los parámetros
     */
    private HttpRequest multipart(String method, Map<String, Object> fields, Map<String, byte[]> uploads)
            throws IOException {
        String boundary = "vistavial-" + UUID.randomUUID();
        var out = new ByteArrayOutputStream();
        for (var field : fields.entrySet()) {
            line(out, "--" + boundary);
            line(out, "Content-Disposition: form-data; name=\"" + field.getKey() + "\"");
            line(out, "Content-Type: text/plain; charset=UTF-8");
            line(out, "");
            Object value = field.getValue();
            line(out, value instanceof String s ? s : JSON.writeValueAsString(value));
        }
        for (var upload : uploads.entrySet()) {
            line(out, "--" + boundary);
            line(out, "Content-Disposition: form-data; name=\"" + upload.getKey() + "\"; filename=\""
                    + upload.getKey() + ".jpg\"");
            line(out, "Content-Type: image/jpeg");
            line(out, "");
            out.write(upload.getValue());
            line(out, "");
        }
        line(out, "--" + boundary + "--");
        return builder(method, Duration.ofSeconds(60))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()))
                .build();
    }

    /**
     * Escribe una línea terminada en CRLF, como exige el formato multipart.
     *
     * @param out flujo de salida
     * @param text texto de la línea, sin el CRLF
     * @throws IOException si falla la escritura
     */
    private static void line(OutputStream out, String text) throws IOException {
        out.write((text + "\r\n").getBytes(StandardCharsets.UTF_8));
    }
}
