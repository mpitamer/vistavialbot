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
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    /** Reintentos tras un error 429 (demasiadas peticiones). */
    private static final int MAX_RATE_LIMIT_RETRIES = 3;
    /** Espera máxima tras un 429 que se hace dentro de una petición; si Telegram pide más, se informa del error. */
    static final int MAX_RETRY_WAIT_SECONDS = 60;
    /** Métodos que cuentan para el límite global de Telegram (unos 30 mensajes por segundo para todo el bot). */
    private static final Set<String> LIMITED = Set.of("sendMessage", "sendPhoto", "sendMediaGroup", "sendVenue",
            "editMessageText", "editMessageMedia", "editMessageReplyMarkup", "deleteMessage");

    private final URI endpoint;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    /** Reparte los envíos para no superar el límite global aunque muchos usuarios pidan cosas a la vez. */
    private final TokenBucket sending = new TokenBucket(25, 30);

    /** Crea el cliente para el bot del token indicado. El token forma parte de la URL y nunca se registra. */
    public TelegramClient(String token) {
        this(URI.create("https://api.telegram.org/bot" + token + "/"));
    }

    /** Crea el cliente contra otra dirección (servidor simulado en las pruebas). */
    TelegramClient(URI endpoint) {
        this.endpoint = endpoint;
    }

    /** Error devuelto por la Bot API. */
    public static final class TelegramException extends IOException {
        private final int code;
        private final String description;

        /** Crea la excepción con el código y la descripción devueltos por Telegram. */
        public TelegramException(int code, String description) {
            super("Telegram " + code + ": " + description);
            this.code = code;
            this.description = description == null ? "" : description;
        }

        /** Código de error de la Bot API (400, 403, 409, 429…). */
        public int code() {
            return code;
        }

        /** Descripción del error devuelta por Telegram. */
        public String description() {
            return description;
        }

        /** Telegram rechaza editar un mensaje sin cambios; no es un error real. */
        public boolean notModified() {
            return description.contains("message is not modified");
        }
    }

    /**
     * Cubo de fichas: admite ráfagas de hasta {@code capacity} envíos y, después, {@code perSecond} por segundo. Las
     * peticiones que superan el ritmo esperan su turno (en hilos virtuales esperar apenas consume recursos) en lugar
     * de recibir un error 429 de Telegram.
     */
    static final class TokenBucket {
        private final double perSecond;
        private final double capacity;
        private double tokens;
        private long last = System.nanoTime();

        /**
         * Crea el cubo lleno.
         *
         * @param perSecond fichas que se recuperan por segundo
         * @param capacity  fichas máximas acumuladas (tamaño de la ráfaga)
         */
        TokenBucket(double perSecond, double capacity) {
            this.perSecond = perSecond;
            this.capacity = capacity;
            this.tokens = capacity;
        }

        /** Reserva {@code n} fichas y devuelve los nanosegundos que hay que esperar antes de usarlas. */
        synchronized long reserve(double n) {
            long now = System.nanoTime();
            tokens = Math.min(capacity, tokens + (now - last) * perSecond / 1e9);
            last = now;
            tokens -= n;
            return tokens >= 0 ? 0 : (long) (-tokens / perSecond * 1e9);
        }
    }

    @Override
    public JsonNode call(String method, Map<String, Object> fields, Map<String, byte[]> uploads) throws Exception {
        if (LIMITED.contains(method)) {
            // Un álbum cuenta como un mensaje por foto.
            int cost = fields.get("media") instanceof List<?> media ? media.size() : 1;
            long wait = sending.reserve(cost);
            if (wait > 0) {
                Thread.sleep(Duration.ofNanos(wait));
            }
        }
        HttpRequest request = uploads.isEmpty() ? json(method, fields) : multipart(method, fields, uploads);
        for (int attempt = 0; ; attempt++) {
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            JsonNode body;
            try {
                body = JSON.readTree(response.body());
            } catch (IOException e) {
                throw new TelegramException(response.statusCode(), "respuesta no válida");
            }
            if (body != null && body.path("ok").asBoolean()) {
                return body.path("result");
            }
            int code = body == null ? response.statusCode() : body.path("error_code").asInt(response.statusCode());
            String description = body == null ? "" : body.path("description").asText("");
            if (code == 429 && attempt < MAX_RATE_LIMIT_RETRIES) {
                int wait = body == null ? 2 : body.at("/parameters/retry_after").asInt(2);
                if (wait <= MAX_RETRY_WAIT_SECONDS) {
                    Thread.sleep(1000L * Math.max(1, wait));
                    continue;
                }
                // Una espera larga no se hace aquí (retendría el carril de un usuario): se informa del error y quien
                // llamó decide (las alertas, por ejemplo, se reintentan en la siguiente comprobación).
            }
            throw new TelegramException(code, description);
        }
    }

    /** Petición base a un método de la Bot API con su tiempo máximo. */
    private HttpRequest.Builder builder(String method, Duration timeout) {
        return HttpRequest.newBuilder(endpoint.resolve(method))
                .timeout(timeout)
                .header("User-Agent", "vistavialbot/1.5");
    }

    /** Petición con los parámetros en JSON (todas salvo las que suben ficheros). */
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

    /** Escribe una línea terminada en CRLF, como exige el formato multipart. */
    private static void line(OutputStream out, String text) throws IOException {
        out.write((text + "\r\n").getBytes(StandardCharsets.UTF_8));
    }
}
