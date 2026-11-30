/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/** Pruebas del reparto de botones para que ningún texto se recorte. */
class KeyboardTest {

    /** Textos de cada fila tal como se envían. */
    @SuppressWarnings("unchecked")
    private static List<List<String>> layout(Keyboard keyboard) {
        var rows = (List<List<Map<String, String>>>) keyboard.markup(UnaryOperator.identity()).get("inline_keyboard");
        return rows.stream().map(r -> r.stream().map(b -> b.get("text")).toList()).toList();
    }

    /** Solo se reparte la fila que no cabe. */
    @Test
    void splitsRowsWhoseTextWouldBeCut() {
        var keyboard = new Keyboard()
                .row("🛣️ Ruta entre dos puntos", "a", "⚙️ Ajustes", "b")
                .row("📷 Cámaras", "c", "📍 Cerca de mí", "d");
        assertEquals(List.of(List.of("🛣️ Ruta entre dos puntos"), List.of("⚙️ Ajustes"),
                List.of("📷 Cámaras", "📍 Cerca de mí")), layout(keyboard), "Solo se reparte la fila que no cabe");
    }

    /** El reparto crea filas equilibradas y conserva el orden. */
    @Test
    void reflowsIntoBalancedRowsKeepingTheOrder() {
        var radii = new Keyboard().row("5 km", "a", "10 km", "b", "✅ 25 km", "c", "50 km", "d", "100 km", "e");
        assertEquals(List.of(List.of("5 km", "10 km", "✅ 25 km"), List.of("50 km", "100 km")), layout(radii));
    }

    /** Las filas marcadas como inseparables no se reparten. */
    @Test
    void keepsRowsMarkedTogether() {
        var keyboard = new Keyboard().row("📷 A-6 · PK 20 · Salida de casa hacia el trabajo", "a", "✏️", "b", "🗑", "c")
                .together();
        assertEquals(1, layout(keyboard).size(), "Un favorito y sus botones ✏️ 🗑 no se separan");
    }

    /** La estimación de ancho coincide con los recortes observados en un móvil. */
    @Test
    void estimatesWidthLikeAPhone() {
        assertTrue(Keyboard.width("🛣️ Ruta entre dos puntos") > Keyboard.budget(2), "No cabía en media fila");
        assertTrue(Keyboard.width("Página 1 de 3") > Keyboard.budget(3), "No cabía en un tercio de fila");
        assertTrue(Keyboard.width("2 de 5") <= Keyboard.budget(3));
        assertEquals(Keyboard.width("⚠ Incidencias"), Keyboard.width("⚠️ Incidencias"), "El selector de emoji no ocupa");
    }

    /** Ningún texto fijo de botón (en ningún idioma, con o sin emojis) se recorta ni ocupando una fila entera. */
    @Test
    void everyButtonTextFitsInAFullRow() throws Exception {
        var tooWide = new ArrayList<String>();
        for (String language : List.of("es", "en")) {
            var p = new Properties();
            try (var in = KeyboardTest.class.getResourceAsStream("/messages_" + language + ".properties")) {
                p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            }
            for (String key : p.stringPropertyNames()) {
                if (!key.startsWith("btn.") && !key.matches("settings\\.(radius|count|direction)|page|group\\..*")) {
                    continue;
                }
                String text = p.getProperty(key).replace("{0}", "100").replace("{1}", "10");
                for (String shown : List.of(text, Messenger.plainLabel(text))) {
                    if (Keyboard.width(shown) > Keyboard.budget(1)) {
                        tooWide.add(language + " " + key + ": " + shown);
                    }
                }
            }
        }
        assertEquals(List.of(), tooWide);
    }
}
