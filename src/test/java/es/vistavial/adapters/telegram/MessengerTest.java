/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import es.vistavial.adapters.telegram.Messenger.AlbumItem;
import es.vistavial.adapters.telegram.Messenger.Target;
import es.vistavial.adapters.telegram.TelegramClient.TelegramException;
import es.vistavial.ports.MessageGateway;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Pruebas de la reutilización de fotos ya subidas a Telegram. */
class MessengerTest {

    /** Telegram falso que devuelve un {@code file_id} por cada foto subida y puede rechazar los ya conocidos. */
    private static final class PhotoGateway implements MessageGateway {
        final List<String> methods = new ArrayList<>();
        final List<Map<String, byte[]>> uploads = new ArrayList<>();
        final List<Map<String, Object>> fields = new ArrayList<>();
        boolean rejectFileIds;
        int next = 1;

        @Override
        public JsonNode call(String method, Map<String, Object> f, Map<String, byte[]> files) throws Exception {
            methods.add(method);
            uploads.add(Map.copyOf(files));
            fields.add(Map.copyOf(f));
            if (rejectFileIds && files.isEmpty()) {
                throw new TelegramException(400, "Bad Request: wrong file identifier");
            }
            if (method.equals("sendMediaGroup")) {
                var messages = new ArrayList<Object>();
                for (Object ignored : (List<?>) f.get("media")) {
                    messages.add(photoMessage());
                }
                return TelegramClient.JSON.valueToTree(messages);
            }
            return TelegramClient.JSON.valueToTree(photoMessage());
        }

        /** Mensaje con una foto en dos tamaños, como los que devuelve Telegram. */
        private Map<String, Object> photoMessage() {
            int id = next++;
            return Map.of("message_id", id, "photo", List.of(Map.of("file_id", "small" + id), Map.of("file_id", "f" + id)));
        }
    }

    /** Una imagen ya subida se reenvía a otros usuarios por su {@code file_id}. */
    @Test
    void reusesUploadedPhotosForOtherUsers() throws Exception {
        var api = new PhotoGateway();
        var out = new Messenger(api);
        byte[] image = {1, 2, 3};
        out.photo(Target.fresh(1, false), image, "A-6", null);
        out.photo(Target.fresh(2, false), image, "A-6", null);
        assertEquals(1, api.uploads.get(0).size(), "La primera vez se sube");
        assertTrue(api.uploads.get(1).isEmpty(), "La segunda se envía por file_id");
        assertEquals("f1", api.fields.get(1).get("photo"), "Se usa la versión de mayor tamaño");

        out.photo(Target.fresh(3, false), new byte[] {1, 2, 3}, "A-6", null);
        assertEquals(1, api.uploads.get(2).size(), "Otra imagen (aunque sea igual) se sube de nuevo");
    }

    /** En un álbum se reutilizan las fotos conocidas y solo se suben las nuevas. */
    @Test
    void albumsReuseKnownPhotosAndUploadTheRest() throws Exception {
        var api = new PhotoGateway();
        var out = new Messenger(api);
        byte[] a = {1};
        byte[] b = {2};
        out.photo(Target.fresh(1, false), a, "a", null);
        out.album(Target.fresh(2, false), List.of(new AlbumItem(a, "a"), new AlbumItem(b, "b")));
        assertEquals(List.of("p1"), List.copyOf(api.uploads.get(1).keySet()), "Solo se sube la imagen nueva");
        var media = (List<?>) api.fields.get(1).get("media");
        assertEquals("f1", ((Map<?, ?>) media.get(0)).get("media"));
        assertEquals("attach://p1", ((Map<?, ?>) media.get(1)).get("media"));
    }

    /** Si Telegram rechaza un {@code file_id}, la imagen se vuelve a subir. */
    @Test
    void uploadsAgainWhenTelegramRejectsAFileId() throws Exception {
        var api = new PhotoGateway();
        var out = new Messenger(api);
        byte[] image = {9};
        out.photo(Target.fresh(1, false), image, "x", null);
        api.rejectFileIds = true;
        out.photo(Target.fresh(2, false), image, "x", null);
        assertEquals(List.of("sendPhoto", "sendPhoto", "sendPhoto"), api.methods);
        assertEquals(1, api.uploads.get(2).size(), "Tras el rechazo se vuelve a subir");
    }
}
