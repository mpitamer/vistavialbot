/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.fasterxml.jackson.databind.JsonNode;
import es.vistavial.ports.MessageGateway;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

/**
 * Telegram falso para las pruebas: registra cada llamada y comprueba que cumple las reglas de la Bot API
 * (HTML válido, longitudes máximas, {@code callback_data} de 64 bytes como máximo y botones con texto).
 */
final class RecordingGateway implements MessageGateway {

    /** Llamada registrada a la Bot API. */
    record Call(String method, Map<String, Object> fields, Map<String, byte[]> uploads) {
        /** Texto o pie de foto del mensaje. */
        String text() {
            Object text = fields.getOrDefault("text", fields.getOrDefault("caption", ""));
            if (fields.get("media") instanceof Map<?, ?> media) {
                text = media.get("caption");
            }
            return String.valueOf(text);
        }

        /** Botones en línea como «texto => acción». */
        @SuppressWarnings("unchecked")
        List<String> buttons() {
            var labels = new ArrayList<String>();
            if (fields.get("reply_markup") instanceof Map<?, ?> markup
                    && markup.get("inline_keyboard") instanceof List<?> rows) {
                for (Object row : rows) {
                    for (Object button : (List<Object>) row) {
                        var b = (Map<String, String>) button;
                        labels.add(b.get("text") + " => " + b.get("callback_data"));
                    }
                }
            }
            return labels;
        }

        /** Acción del primer botón cuyo texto contiene {@code label}. */
        String action(String label) {
            return buttons().stream().filter(b -> b.split(" => ")[0].contains(label)).findFirst()
                    .map(b -> b.split(" => ")[1].substring(Keyboard.VERSION.length() + 1))
                    .orElseThrow(() -> new AssertionError("No hay botón «" + label + "» en " + buttons()));
        }
    }

    private static final Set<String> TAGS = Set.of("b", "i", "u", "s", "code", "pre", "blockquote", "a", "tg-spoiler");
    private static final Pattern TAG = Pattern.compile("<(/?)([a-z-]+)(\\s[^>]*)?>");

    final List<Call> calls = new CopyOnWriteArrayList<>();
    private int nextMessageId = 100;

    @Override
    public JsonNode call(String method, Map<String, Object> fields, Map<String, byte[]> uploads) {
        var call = new Call(method, fields, uploads);
        validate(call);
        calls.add(call);
        return switch (method) {
            case "sendMessage", "sendPhoto", "sendVenue" ->
                    TelegramClient.JSON.valueToTree(Map.of("message_id", nextMessageId++));
            case "getMe" -> TelegramClient.JSON.valueToTree(Map.of("username", "vistavialbot"));
            default -> TelegramClient.JSON.valueToTree(true);
        };
    }

    /** Comprueba longitudes, mensajes vacíos, HTML y botones según las reglas de Telegram. */
    private static void validate(Call call) {
        String text = call.text();
        if (call.fields().containsKey("text")) {
            assertTrue(text.length() <= Views.TEXT_LIMIT, "Texto demasiado largo: " + text.length());
            assertFalse(text.isBlank(), "Mensaje vacío en " + call.method());
        }
        if (call.fields().containsKey("caption") || call.fields().get("media") instanceof Map) {
            assertTrue(text.length() <= Views.CAPTION_LIMIT, "Pie de foto demasiado largo: " + text.length());
        }
        if ("HTML".equals(call.fields().get("parse_mode")) || call.fields().get("media") instanceof Map) {
            checkHtml(text);
        }
        for (String button : call.buttons()) {
            String[] parts = button.split(" => ");
            assertFalse(parts[0].isBlank(), "Botón sin texto: " + button);
            if (parts.length > 1 && !parts[1].equals("null")) {
                assertTrue(parts[1].getBytes(StandardCharsets.UTF_8).length <= 64, "callback_data > 64 bytes: " + button);
            }
        }
    }

    /** Comprueba que el texto solo usa etiquetas admitidas por Telegram, bien anidadas, y que «&lt;» está escapado. */
    static void checkHtml(String html) {
        Deque<String> open = new ArrayDeque<>();
        var m = TAG.matcher(html);
        int last = 0;
        while (m.find()) {
            checkText(html.substring(last, m.start()), html);
            last = m.end();
            String name = m.group(2);
            if (!TAGS.contains(name)) {
                fail("Etiqueta no admitida <" + name + "> en: " + html);
            }
            if (m.group(1).isEmpty()) {
                open.push(name);
            } else if (open.isEmpty() || !open.pop().equals(name)) {
                fail("Etiqueta </" + name + "> mal anidada en: " + html);
            }
        }
        checkText(html.substring(last), html);
        if (!open.isEmpty()) {
            fail("Etiquetas sin cerrar " + open + " en: " + html);
        }
    }

    /** Comprueba que un fragmento de texto entre etiquetas tiene escapados {@code <}, {@code >} y {@code &}. */
    private static void checkText(String fragment, String html) {
        if (fragment.contains("<") || fragment.contains(">")) {
            fail("Símbolo < o > sin escapar en: " + html);
        }
        if (fragment.matches("(?s).*&(?!amp;|lt;|gt;|quot;|#\\d+;).*")) {
            fail("& sin escapar en: " + html);
        }
    }

    /**
     * Comprueba que el último mensaje visible enviado desde {@code from} permite volver al menú (botón en
     * línea con la acción {@code menu} o botón «Menú» en un teclado de respuesta).
     * La única excepción es la bienvenida, que exige aceptar el aviso de uso.
     */
    void assertCanGoHome(int from) {
        var screens = Set.of("sendMessage", "editMessageText", "sendPhoto", "editMessageMedia", "sendVenue");
        Call lastScreen = null;
        for (int i = from; i < calls.size(); i++) {
            if (screens.contains(calls.get(i).method())) {
                lastScreen = calls.get(i);
            }
        }
        if (lastScreen == null) {
            return; // Solo una notificación breve (toast) o una edición de botones.
        }
        String markup = String.valueOf(lastScreen.fields().get("reply_markup"));
        boolean home = markup.contains("callback_data=" + Keyboard.VERSION + ":menu")
                || markup.contains("text=🏠") || markup.contains("text=Menú") || markup.contains("text=Menu")
                || lastScreen.buttons().stream().anyMatch(b -> b.endsWith(":accept"))
                // Quien no tiene permiso no tiene a dónde volver.
                || String.valueOf(lastScreen.text()).contains("No tienes permiso")
                // El propio menú principal.
                || lastScreen.buttons().stream().anyMatch(b -> b.endsWith(" => " + Keyboard.VERSION + ":types"))
                        && lastScreen.buttons().stream().anyMatch(b -> b.endsWith(" => " + Keyboard.VERSION + ":set"));
        if (!home) {
            fail("Pantalla sin forma de volver al menú (" + lastScreen.method() + "): " + lastScreen.text()
                    + "\nBotones: " + lastScreen.buttons());
        }
    }

    /** Última llamada. */
    Call last() {
        return calls.getLast();
    }

    /** Último mensaje visible (texto o foto) enviado o editado. */
    Call lastScreen() {
        for (int i = calls.size() - 1; i >= 0; i--) {
            String m = calls.get(i).method();
            if (Set.of("sendMessage", "editMessageText", "sendPhoto", "editMessageMedia", "sendMediaGroup", "sendVenue")
                    .contains(m)) {
                return calls.get(i);
            }
        }
        throw new AssertionError("No se ha mostrado ninguna pantalla");
    }

    /** Número de llamadas a un método. */
    long count(String method) {
        return calls.stream().filter(c -> c.method().equals(method)).count();
    }

    /** Textos de las notificaciones breves, en orden. */
    List<String> toasts() {
        return calls.stream().filter(c -> c.method().equals("answerCallbackQuery"))
                .map(c -> String.valueOf(c.fields().getOrDefault("text", ""))).toList();
    }

    /** Olvida las llamadas registradas. */
    void clear() {
        calls.clear();
    }
}
