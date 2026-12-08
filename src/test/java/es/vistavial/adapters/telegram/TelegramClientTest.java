/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import es.vistavial.adapters.telegram.TelegramClient.TelegramException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Protocolo HTTP de la Bot API contra un servidor local. */
class TelegramClientTest {

    private HttpServer server;
    private TelegramClient client;
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final AtomicInteger attempts = new AtomicInteger();

    /** Arranca un servidor HTTP local que simula la Bot API. */
    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/bot/", exchange -> {
            String method = exchange.getRequestURI().getPath().substring("/bot/".length());
            bodies.add(exchange.getRequestHeaders().getFirst("Content-Type") + "\n"
                    + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String reply = switch (method) {
                case "getMe" -> "{\"ok\":true,\"result\":{\"username\":\"vistavialbot\"}}";
                case "limited" -> attempts.incrementAndGet() == 1
                        ? "{\"ok\":false,\"error_code\":429,\"description\":\"Too Many Requests\",\"parameters\":{\"retry_after\":1}}"
                        : "{\"ok\":true,\"result\":true}";
                case "slow" -> "{\"ok\":false,\"error_code\":429,\"description\":\"Too Many Requests\","
                        + "\"parameters\":{\"retry_after\":120}}";
                case "editMessageText" -> "{\"ok\":false,\"error_code\":400,\"description\":\"Bad Request: message is not modified\"}";
                case "broken" -> "<html>Bad Gateway</html>";
                default -> "{\"ok\":true,\"result\":true}";
            };
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(method.equals("broken") ? 502 : 200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        client = new TelegramClient(URI.create("http://localhost:" + server.getAddress().getPort() + "/bot/"));
    }

    /** Detiene el servidor simulado. */
    @AfterEach
    void stop() {
        server.stop(0);
    }

    /** Envía JSON sin ficheros y {@code multipart/form-data} con ficheros. */
    @Test
    void sendsJsonAndMultipart() throws Exception {
        assertEquals("vistavialbot", client.call("getMe", Map.of()).path("username").asText());
        assertTrue(bodies.getLast().startsWith("application/json"));

        client.call("sendPhoto", Map.of("chat_id", 1, "caption", "<b>Hola</b> ñ"), Map.of("photo", new byte[] {1, 2}));
        String multipart = bodies.getLast();
        assertTrue(multipart.startsWith("multipart/form-data; boundary="));
        assertTrue(multipart.contains("name=\"caption\""));
        assertTrue(multipart.contains("<b>Hola</b> ñ"));
        assertTrue(multipart.contains("filename=\"photo.jpg\""));
    }

    /** Reintenta tras un 429 respetando {@code retry_after} e informa de los demás errores sin exponer el token. */
    @Test
    void retriesAfterRateLimitAndReportsErrors() throws Exception {
        assertTrue(client.call("limited", Map.of()).asBoolean());
        assertEquals(2, attempts.get());
        long begin = System.nanoTime();
        assertEquals(429, assertThrows(TelegramException.class, () -> client.call("slow", Map.of())).code());
        assertTrue(System.nanoTime() - begin < 5_000_000_000L, "Una espera de 120 s no se hace reteniendo el hilo");
        var error = assertThrows(TelegramException.class, () -> client.call("editMessageText", Map.of()));
        assertEquals(400, error.code());
        assertTrue(error.notModified());
        assertFalse(error.getMessage().contains("bot/"), "El mensaje de error no expone la URL con el token");
    }

    /** Una respuesta que no es JSON (una página de error de un intermediario) se informa con su código HTTP. */
    @Test
    void reportsAResponseThatIsNotJson() {
        var error = assertThrows(TelegramException.class, () -> client.call("broken", Map.of()));
        assertEquals(502, error.code());
        assertEquals("respuesta no válida", error.description());
    }
}
