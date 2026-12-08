/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import es.vistavial.adapters.telegram.TelegramClient.TelegramException;
import es.vistavial.ports.MessageGateway;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * Envía y edita mensajes de Telegram aplicando las preferencias de presentación del usuario.
 *
 * <p>Al navegar por los menús se edita el mensaje existente en lugar de enviar otro, para no llenar el chat.
 * Si el usuario activó la «lectura simplificada», se eliminan los emojis de textos y botones: los lectores de
 * pantalla los leen en voz alta («flecha hacia arriba», «círculo rojo»…) y entorpecen la escucha.
 */
public final class Messenger {

    /**
     * Destino de una respuesta: el chat y, si la acción viene de un botón, el mensaje que lo contiene.
     *
     * @param chatId chat de la respuesta
     * @param messageId mensaje de origen, o 0 si no hay
     * @param photo {@code true} si el mensaje de origen es una foto
     * @param plain {@code true} si el usuario usa lectura simplificada (sin emojis)
     */
    public record Target(long chatId, int messageId, boolean photo, boolean plain) {
        /**
         * Destino sin mensaje de origen: la respuesta siempre se envía como mensaje nuevo.
         *
         * @param chatId chat de la respuesta
         * @param plain {@code true} si el usuario usa lectura simplificada
         * @return el destino
         */
        public static Target fresh(long chatId, boolean plain) {
            return new Target(chatId, 0, false, plain);
        }

        /**
         * El mismo chat, pero forzando un mensaje nuevo en lugar de editar el de origen.
         *
         * @return el destino sin mensaje de origen
         */
        public Target asNew() {
            return new Target(chatId, 0, false, plain);
        }
    }

    /**
     * Imagen de un álbum.
     *
     * @param jpeg imagen en JPEG
     * @param caption pie de foto en HTML de Telegram
     */
    public record AlbumItem(byte[] jpeg, String caption) {
    }

    /** Cliente de la Bot API. */
    private final MessageGateway api;
    /**
     * {@code file_id} de cada imagen ya subida.
     * La clave es el propio array de la caché de imágenes (los arrays se comparan por identidad), así que la
     * entrada desaparece sola cuando la imagen caduca y se descarta.
     */
    private final Map<byte[], String> uploaded = Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * Crea el mensajero sobre el cliente de la Bot API.
     *
     * @param api cliente de la Bot API
     */
    public Messenger(MessageGateway api) {
        this.api = api;
    }

    /**
     * Cliente de la Bot API, para los métodos que no tienen envoltorio propio.
     *
     * @return el cliente
     */
    public MessageGateway api() {
        return api;
    }

    /**
     * Elimina los pictogramas emoji (no los dígitos ni la puntuación) y limpia los espacios sobrantes.
     *
     * @param text texto
     * @return el texto sin emojis
     */
    static String stripEmoji(String text) {
        var out = new StringBuilder(text.length());
        text.codePoints().filter(cp -> !isEmoji(cp)).forEach(out::appendCodePoint);
        String s = LEADING.matcher(out).replaceAll("");
        s = REPEATED_SPACES.matcher(s).replaceAll(" ");
        s = TRAILING.matcher(s).replaceAll("");
        return EMPTY_PARENTHESES.matcher(s).replaceAll("").strip();
    }

    /**
     * Indica si un carácter es parte de un emoji o un símbolo que se quita en lectura simplificada:
     * pictogramas, selector de variación (U+FE0F), unión (U+200D), tecla (U+20E3), flechas (U+2190–21FF,
     * U+2B00–2BFF), letras de bandera (U+1F1E6–1F1FF) y viñeta «•» (U+2022).
     *
     * @param cp punto de código
     * @return {@code true} si se quita
     */
    private static boolean isEmoji(int cp) {
        return Character.isExtendedPictographic(cp) || isEmojiMark(cp) || isArrowOrFlagLetter(cp);
    }

    /**
     * Indica si un carácter es uno de los que acompañan a los emojis: selector de variación (U+FE0F), unión
     * (U+200D), tecla (U+20E3) o viñeta «•» (U+2022).
     *
     * @param cp punto de código
     * @return {@code true} si lo es
     */
    private static boolean isEmojiMark(int cp) {
        return cp == 0xFE0F || cp == 0x200D || cp == 0x20E3 || cp == 0x2022;
    }

    /**
     * Indica si un carácter es una flecha (U+2190–21FF, U+2B00–2BFF) o una letra de bandera (U+1F1E6–1F1FF).
     *
     * @param cp punto de código
     * @return {@code true} si lo es
     */
    private static boolean isArrowOrFlagLetter(int cp) {
        return cp >= 0x2190 && cp <= 0x21FF
                || cp >= 0x2B00 && cp <= 0x2BFF
                || cp >= 0x1F1E6 && cp <= 0x1F1FF;
    }

    /** Espacios y viñetas «·» al principio de cada línea, que quedan al quitar el emoji que las seguía. */
    private static final Pattern LEADING = Pattern.compile("(?m)^[ \\t·]+");
    /** Dos o más espacios seguidos. */
    private static final Pattern REPEATED_SPACES = Pattern.compile("[ \\t]{2,}");
    /** Espacios al final de cada línea. */
    private static final Pattern TRAILING = Pattern.compile("(?m)[ \\t]+$");
    /** Paréntesis que se han quedado vacíos. */
    private static final Pattern EMPTY_PARENTHESES = Pattern.compile("\\(\\s*\\)");

    /**
     * Transformación de los textos según las preferencias del destino: sin emojis en lectura simplificada.
     *
     * @param target destino
     * @return la transformación (identidad si no usa lectura simplificada)
     */
    private static UnaryOperator<String> filter(Target target) {
        return target.plain() ? Messenger::plainLabel : UnaryOperator.identity();
    }

    /**
     * Quita los emojis salvo que el texto quede vacío (botones formados solo por un icono, como ✏️).
     *
     * @param text texto del botón
     * @return el texto sin emojis, o el original si quedaría vacío
     */
    static String plainLabel(String text) {
        String plain = stripEmoji(text);
        return plain.isBlank() ? text : plain;
    }

    /**
     * Muestra un texto: edita el mensaje de origen si es posible o envía uno nuevo.
     *
     * @param target destino
     * @param html texto en HTML de Telegram
     * @param keyboard teclado en línea, o {@code null}
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    public void text(Target target, String html, Keyboard keyboard) throws Exception {
        var f = filter(target);
        String body = Views.shortenHtml(f.apply(html), Views.TEXT_LIMIT);
        var fields = new HashMap<String, Object>();
        fields.put("chat_id", target.chatId());
        fields.put("text", body);
        fields.put("parse_mode", "HTML");
        fields.put("link_preview_options", Map.of("is_disabled", true));
        if (keyboard != null && !keyboard.isEmpty()) {
            fields.put("reply_markup", keyboard.markup(f));
        }
        if (target.messageId() != 0 && !target.photo()) {
            fields.put("message_id", target.messageId());
            try {
                api.call("editMessageText", fields);
                return;
            } catch (TelegramException e) {
                if (e.notModified()) {
                    return;
                }
                if (e.code() != 400) {
                    throw e;
                }
            }
            fields.remove("message_id");
        }
        api.call("sendMessage", fields);
    }

    /**
     * Envía un texto con un teclado de respuesta (por ejemplo, para pedir la ubicación).
     *
     * @param target destino
     * @param html texto en HTML de Telegram
     * @param replyKeyboard teclado de respuesta ({@code reply_markup})
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    public void request(Target target, String html, Map<String, Object> replyKeyboard) throws Exception {
        var fields = new HashMap<String, Object>();
        fields.put("chat_id", target.chatId());
        fields.put("text", filter(target).apply(html));
        fields.put("parse_mode", "HTML");
        fields.put("reply_markup", replyKeyboard);
        api.call("sendMessage", fields);
    }

    /**
     * Muestra una foto.
     * Si el origen ya es una foto se sustituye ({@code editMessageMedia}); si era un menú de texto, se envía
     * la foto y se borra el menú para mantener el chat ordenado.
     *
     * @param target destino
     * @param jpeg imagen en JPEG
     * @param caption pie de foto en HTML de Telegram
     * @param keyboard teclado en línea, o {@code null}
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    public void photo(Target target, byte[] jpeg, String caption, Keyboard keyboard) throws Exception {
        var f = filter(target);
        String text = Views.shortenHtml(f.apply(caption), Views.CAPTION_LIMIT);
        var fields = new HashMap<String, Object>();
        fields.put("chat_id", target.chatId());
        if (keyboard != null && !keyboard.isEmpty()) {
            fields.put("reply_markup", keyboard.markup(f));
        }
        if (target.messageId() != 0 && target.photo()) {
            fields.put("message_id", target.messageId());
            try {
                sendImages("editMessageMedia", fields, List.of(jpeg), (media, ref) -> fields.put("media",
                        Map.of("type", "photo", "media", ref, "caption", text, "parse_mode", "HTML")));
                return;
            } catch (TelegramException e) {
                if (e.notModified()) {
                    return;
                }
                if (e.code() != 400) {
                    throw e;
                }
            }
            fields.remove("message_id");
            fields.remove("media");
        }
        fields.put("caption", text);
        fields.put("parse_mode", "HTML");
        sendImages("sendPhoto", fields, List.of(jpeg), (media, ref) -> fields.put("photo", ref));
        if (target.messageId() != 0 && !target.photo()) {
            delete(target);
        }
    }

    /** Coloca en la petición la referencia a una imagen: un {@code file_id} ya subido o {@code attach://nombre}. */
    @FunctionalInterface
    private interface Placer {
        /**
         * Coloca la referencia de una imagen.
         *
         * @param index posición de la imagen en la petición
         * @param reference {@code file_id} o {@code attach://nombre}
         */
        void place(int index, String reference);
    }

    /**
     * Envía una petición con imágenes.
     * Las que ya se subieron antes (la misma imagen de la caché, pedida por otro usuario) se envían por su
     * {@code file_id}, sin volver a subirlas: con muchos usuarios mirando las mismas cámaras se ahorra casi
     * todo el tráfico de subida.
     * Si Telegram rechaza un {@code file_id}, se repite subiendo los datos.
     *
     * @param method método de la Bot API
     * @param fields parámetros, que {@code placer} completa con las referencias de las imágenes
     * @param images imágenes en JPEG, en orden
     * @param placer coloca cada referencia en {@code fields}
     * @return el resultado de la llamada
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private JsonNode sendImages(String method, Map<String, Object> fields, List<byte[]> images, Placer placer)
            throws Exception {
        var files = new LinkedHashMap<String, byte[]>();
        boolean reused = false;
        for (int i = 0; i < images.size(); i++) {
            String fileId = uploaded.get(images.get(i));
            if (fileId != null) {
                reused = true;
                placer.place(i, fileId);
            } else {
                String name = "p" + i;
                files.put(name, images.get(i));
                placer.place(i, "attach://" + name);
            }
        }
        JsonNode result;
        try {
            result = api.call(method, fields, files);
        } catch (TelegramException e) {
            if (!reused || e.code() != 400 || e.notModified()) {
                throw e;
            }
            images.forEach(uploaded::remove);
            return sendImages(method, fields, images, placer);
        }
        remember(images, result);
        return result;
    }

    /**
     * Guarda el {@code file_id} de cada foto enviada (Telegram devuelve el mensaje o la lista de mensajes).
     *
     * @param images imágenes enviadas, en orden
     * @param result resultado de la llamada
     */
    private void remember(List<byte[]> images, JsonNode result) {
        if (result == null) {
            return;
        }
        for (int i = 0; i < images.size(); i++) {
            JsonNode message = result.isArray() ? result.path(i) : result;
            JsonNode sizes = message.path("photo");
            if (sizes.isArray() && !sizes.isEmpty()) {
                uploaded.put(images.get(i), sizes.get(sizes.size() - 1).path("file_id").asText());
            }
        }
    }

    /**
     * Borra el mensaje de origen del destino, si se puede.
     *
     * @param target destino
     */
    public void delete(Target target) {
        try {
            api.call("deleteMessage", Map.of("chat_id", target.chatId(), "message_id", target.messageId()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // Se conserva para que el carril que se está cerrando termine.
        } catch (Exception ignored) {
            // Telegram solo permite borrar mensajes de menos de 48 h; no es un error relevante.
        }
    }

    /**
     * Envía hasta 10 imágenes por álbum; con una sola imagen, una foto normal.
     *
     * @param target destino
     * @param items imágenes con su pie
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    public void album(Target target, List<AlbumItem> items) throws Exception {
        var f = filter(target);
        for (int first = 0; first < items.size(); first += 10) {
            var chunk = items.subList(first, Math.min(items.size(), first + 10));
            var images = chunk.stream().map(AlbumItem::jpeg).toList();
            if (chunk.size() == 1) {
                var fields = new HashMap<String, Object>();
                fields.put("chat_id", target.chatId());
                fields.put("caption", Views.shortenHtml(f.apply(chunk.getFirst().caption()), Views.CAPTION_LIMIT));
                fields.put("parse_mode", "HTML");
                sendImages("sendPhoto", fields, images, (i, ref) -> fields.put("photo", ref));
                continue;
            }
            var media = new ArrayList<Map<String, String>>();
            chunk.forEach(item -> media.add(null));
            var fields = new HashMap<String, Object>();
            fields.put("chat_id", target.chatId());
            fields.put("media", media);
            sendImages("sendMediaGroup", fields, images, (i, ref) -> media.set(i, Map.of("type", "photo",
                    "media", ref, "caption", Views.shortenHtml(f.apply(chunk.get(i).caption()), Views.CAPTION_LIMIT),
                    "parse_mode", "HTML")));
        }
    }

    /**
     * Notificación breve sobre el botón pulsado (aparece unos segundos en la parte superior del chat).
     *
     * @param callbackId identificador de la pulsación ({@code callback_query})
     * @param text texto de la notificación, o cadena vacía
     * @param plain {@code true} si el usuario usa lectura simplificada
     */
    public void toast(String callbackId, String text, boolean plain) {
        if (callbackId == null || callbackId.isEmpty()) {
            return;
        }
        var fields = new HashMap<String, Object>();
        fields.put("callback_query_id", callbackId);
        if (text != null && !text.isEmpty()) {
            fields.put("text", Views.shorten(plain ? stripEmoji(text) : text, 190));
        }
        try {
            api.call("answerCallbackQuery", fields);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // Se conserva para que el carril que se está cerrando termine.
        } catch (Exception ignored) {
            // La consulta caduca a los pocos segundos; si ya caducó no hay nada que hacer.
        }
    }

    /**
     * Empieza a mostrar «enviando foto…» sin esperar a Telegram, para que el indicador viaje mientras se
     * descargan las imágenes en lugar de retrasar la respuesta una ida y vuelta (unos 60–100 ms).
     *
     * @param chatId chat
     * @param action acción de {@code sendChatAction}, p. ej. {@code upload_photo}
     * @return el indicador en curso; hay que esperarlo con {@link Typing#await()} antes de enviar la
     * respuesta
     */
    public Typing typingWhile(long chatId, String action) {
        return new Typing(Thread.ofVirtual().name("typing").start(() -> typing(chatId, action)));
    }

    /**
     * Indicador «enviando foto…» que se envía en paralelo con la preparación de la respuesta (véase
     * {@link #typingWhile(long, String)}).
     * Antes de enviar la respuesta hay que llamar a {@link #await()}: si el indicador llegase después de la
     * foto, Telegram lo mostraría unos segundos sobre una respuesta ya enviada.
     */
    public static final class Typing {
        /** Hilo que envía el indicador, o {@code null} si no se envía ninguno. */
        private final Thread sender;

        /**
         * Crea el indicador.
         *
         * @param sender hilo que lo envía, o {@code null} si no se envía ninguno
         */
        Typing(Thread sender) {
            this.sender = sender;
        }

        /** Indicador que no se envía: la respuesta va a ser inmediata. */
        public static final Typing NONE = new Typing(null);

        /**
         * Espera a que Telegram haya recibido el indicador (como mucho 5 s; si tarda más, se continúa sin
         * él).
         *
         * @throws InterruptedException si se interrumpe la espera
         */
        public void await() throws InterruptedException {
            if (sender != null) {
                sender.join(java.time.Duration.ofSeconds(5));
            }
        }
    }

    /**
     * Muestra «escribiendo…» o «enviando foto…» mientras se prepara una respuesta lenta y espera la
     * confirmación de Telegram.
     *
     * @param chatId chat
     * @param action acción de {@code sendChatAction}, p. ej. {@code typing} o {@code upload_photo}
     */
    private void typing(long chatId, String action) {
        try {
            api.call("sendChatAction", Map.of("chat_id", chatId, "action", action));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // Se conserva para que el carril que se está cerrando termine.
        } catch (Exception ignored) {
            // Indicador cosmético.
        }
    }
}
