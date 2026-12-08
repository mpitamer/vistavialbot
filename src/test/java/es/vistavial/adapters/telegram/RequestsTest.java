/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import static es.vistavial.TestData.camera;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import es.vistavial.application.CameraCatalog;
import es.vistavial.domain.Direction;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Descripción de cada consulta para el registro de actividad. */
class RequestsTest {

    /** Catálogo con una cámara de la A-6. */
    private final CameraCatalog catalog = new CameraCatalog(List.of(camera("a", 20, Direction.UP)));

    /** Actualización a partir de un mapa. */
    private static JsonNode update(Map<String, Object> fields) {
        return TelegramClient.JSON.valueToTree(fields);
    }

    /** Mensaje de un chat del tipo indicado. */
    private static JsonNode message(String type, Map<String, Object> content) {
        var m = new java.util.HashMap<String, Object>(content);
        m.put("chat", Map.of("id", 1, "type", type));
        return update(Map.of("message", m));
    }

    /** Botón pulsado. */
    private Optional<String> press(String data) {
        return Requests.describe(update(Map.of("callback_query", Map.of("data", data))), catalog);
    }

    /** Los textos y comandos se anotan tal cual, y las ubicaciones con sus coordenadas. */
    @Test
    void describesMessages() {
        assertEquals(Optional.of("«A-6 km 20»"), Requests.describe(message("private", Map.of("text", " A-6 km 20 ")), catalog));
        assertEquals(Optional.of("/cerca"), Requests.describe(message("private", Map.of("text", "/cerca")), catalog));
        assertEquals(Optional.of("Ubicación 40.420, -3.700"), Requests.describe(message("private",
                Map.of("location", Map.of("latitude", 40.42, "longitude", -3.7))), catalog));
        assertEquals(Optional.empty(), Requests.describe(message("private", Map.of("sticker", Map.of())), catalog));
        assertEquals(Optional.empty(), Requests.describe(message("group", Map.of("text", "hola")), catalog),
                "El bot no atiende grupos");
        assertEquals(Optional.empty(), Requests.describe(update(Map.of("inline_query", Map.of("query", "A"))), catalog),
                "El modo inline manda una consulta por letra");
        assertEquals(Optional.empty(), Requests.describe(update(Map.of("edited_message", Map.of())), catalog));
    }

    /** Los botones se anotan con lo que muestran, y los de una cámara con la cámara. */
    @Test
    void describesButtons() {
        assertEquals(Optional.of("Cámara A-6 PK 20,0"), press("2:cam:a"));
        assertEquals(Optional.of("Cámara siguiente a A-6 PK 20,0"), press("2:nx:a"));
        assertEquals(Optional.of("Cámara z"), press("2:cam:z"), "Cámara que ya no está en el catálogo");
        assertEquals(Optional.of("Cámaras de la A6 en el PK 20.0"), press("2:pk:A6:20.0:BOTH:0"));
        assertEquals(Optional.of("Incidencias en MADRID"), press("2:ip:MADRID:0"));
        assertEquals(Optional.of("Cámaras: carreteras"), press("2:grp"), "Sin argumentos no quedan huecos");
        assertEquals(Optional.of("Cerca de Getafe"), press("2:mun:28065"));
        assertEquals(Optional.of("Gestiona sus favoritos"), press("2:fd:3"));
        assertEquals(Optional.of("Gestiona sus alertas"), press("2:atm:07:30"));
        assertEquals(Optional.of("Cambia sus ajustes"), press("2:rad:10"));
        assertEquals(Optional.of("Botón: xyz"), press("2:xyz"));
        assertEquals(Optional.empty(), press("2:noop"), "Cambiar de página no aporta nada");
        assertEquals(Optional.empty(), press("sin-version"));
    }
}
