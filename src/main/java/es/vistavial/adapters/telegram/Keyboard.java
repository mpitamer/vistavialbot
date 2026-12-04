/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * Constructor de teclados en línea ({@code inline_keyboard}).
 *
 * <p>Cada botón lleva una acción con el prefijo de versión {@link #VERSION}; así los botones de mensajes antiguos se
 * reconocen y no provocan errores tras una actualización del bot. Telegram limita {@code callback_data} a 64 bytes.
 *
 * <p>Telegram recorta el texto de los botones que no caben («Ruta entre dos punt…»). Para evitarlo, al generar el
 * teclado se estima el ancho de cada texto y, si una fila no cabe en un móvil estrecho, se reparte en más filas
 * (ver {@link #fits}). Las filas marcadas con {@link #together()} se respetan siempre.
 */
public final class Keyboard {

    /** Prefijo de versión de las acciones. Cambiarlo invalida (de forma controlada) los botones ya enviados. */
    public static final String VERSION = "2";
    /** Límite de Telegram para {@code callback_data}. */
    private static final int MAX_CALLBACK_BYTES = 64;

    /**
     * Botón de un teclado.
     *
     * @param text texto del botón
     * @param action acción sin prefijo de versión, o {@code null} si es un enlace
     * @param url dirección web, o {@code null} si es una acción
     */
    public record Button(String text, String action, String url) {
        /**
         * Botón que ejecuta {@code action} en el bot.
         *
         * @param text texto del botón
         * @param action acción, sin prefijo de versión
         * @return el botón
         */
        public static Button of(String text, String action) {
            return new Button(text, action, null);
        }

        /**
         * Botón que abre una dirección web.
         *
         * @param text texto del botón
         * @param url dirección web
         * @return el botón
         */
        public static Button link(String text, String url) {
            return new Button(text, null, url);
        }
    }

    /**
     * Ancho disponible para el texto de un botón, en unidades de {@link #width} (aprox. una letra), según cuántos
     * botones comparten la fila. Calibrado con un móvil en el que «🛣️ Ruta entre dos puntos» (21) no cabía en media fila,
     * «Página 1 de 3» (10,7) no cabía en un tercio y «🚨 Avisos de cortes y accidentes: no» (31) apenas cabía en una
     * fila entera, con margen para pantallas más estrechas.
     *
     * @param columns botones de la fila
     * @return el ancho disponible por botón
     */
    static double budget(int columns) {
        return switch (columns) {
            case 1 -> 28;
            case 2 -> 17;
            case 3 -> 9.5;
            default -> 28.0 / columns - 1.5;
        };
    }

    /**
     * Ancho aproximado de un texto: los emojis ocupan como dos letras; los espacios y signos estrechos, media.
     *
     * @param text texto del botón
     * @return el ancho aproximado
     */
    static double width(String text) {
        double w = 0;
        for (int cp : text.codePoints().toArray()) {
            if (cp == 0xFE0F || cp == 0x200D) {
                continue;
            }
            if (Character.isExtendedPictographic(cp) || cp >= 0x1F000) {
                w += 2;
            } else if (" .,:;'·|‹›!¡iIlíjt1()/-–".indexOf(cp) >= 0) {
                w += 0.5;
            } else if ("mwMWÑ".indexOf(cp) >= 0) {
                w += 1.4;
            } else if (Character.isUpperCase(cp)) {
                w += 1.2;
            } else {
                w += 1;
            }
        }
        return w;
    }

    /**
     * {@code true} si todos los textos caben en una fila de {@code labels.size()} botones.
     *
     * @param labels textos de la fila
     * @return {@code true} si caben
     */
    static boolean fits(List<String> labels) {
        return labels.stream().allMatch(l -> width(l) <= budget(labels.size()));
    }

    /**
     * Reparte una fila que no cabe en el menor número de filas equilibradas en las que sí cabe, manteniendo el orden.
     * Si un texto no cabe ni solo en su fila, queda en una fila propia (Telegram lo recortará).
     *
     * @param labels textos de la fila
     * @return las filas resultantes, como posiciones de los botones
     */
    static List<List<Integer>> reflow(List<String> labels) {
        int n = labels.size();
        for (int lines = 1; lines < n; lines++) {
            int columns = (n + lines - 1) / lines;
            var split = new ArrayList<List<Integer>>();
            boolean ok = true;
            for (int from = 0; from < n; from += columns) {
                var part = new ArrayList<Integer>();
                for (int i = from; i < Math.min(n, from + columns); i++) {
                    part.add(i);
                }
                ok &= fits(part.stream().map(labels::get).toList());
                split.add(part);
            }
            if (ok) {
                return split;
            }
        }
        var single = new ArrayList<List<Integer>>();
        for (int i = 0; i < n; i++) {
            single.add(List.of(i));
        }
        return single;
    }

    /** Filas en el orden en que se añadieron. */
    private final List<List<Button>> rows = new ArrayList<>();
    /** Índices de las filas que no se reparten aunque no quepan. */
    private final Set<Integer> together = new HashSet<>();

    /** Crea un teclado vacío; las filas se añaden con {@link #row(String...)} y los demás métodos {@code row}. */
    public Keyboard() {
    }

    /**
     * Añade una fila; los argumentos alternan texto y acción.
     *
     * @param textActionPairs texto y acción de cada botón, alternados
     * @return este teclado, para encadenar llamadas
     */
    public Keyboard row(String... textActionPairs) {
        if (textActionPairs.length % 2 != 0) {
            throw new IllegalArgumentException("Se esperaban pares texto/acción");
        }
        var row = new ArrayList<Button>();
        for (int i = 0; i < textActionPairs.length; i += 2) {
            row.add(Button.of(textActionPairs[i], textActionPairs[i + 1]));
        }
        return add(row);
    }

    /**
     * Añade una fila de botones (las filas vacías se ignoran).
     *
     * @param row botones de la fila
     * @return este teclado, para encadenar llamadas
     * @throws IllegalArgumentException si alguna acción supera los 64 bytes que admite Telegram
     */
    public Keyboard add(List<Button> row) {
        if (!row.isEmpty()) {
            row.forEach(Keyboard::validate);
            rows.add(List.copyOf(row));
        }
        return this;
    }

    /**
     * Marca la última fila para que nunca se reparta, aunque no quepa (por ejemplo, un favorito con sus botones ✏️ y
     * 🗑: separarlos haría dudar de a qué favorito corresponden).
     *
     * @return este teclado, para encadenar llamadas
     */
    public Keyboard together() {
        if (!rows.isEmpty()) {
            together.add(rows.size() - 1);
        }
        return this;
    }

    /**
     * Distribuye los botones en filas de {@code columns}.
     *
     * @param buttons botones
     * @param columns botones por fila
     * @return este teclado, para encadenar llamadas
     */
    public Keyboard grid(List<Button> buttons, int columns) {
        for (int i = 0; i < buttons.size(); i += columns) {
            add(buttons.subList(i, Math.min(buttons.size(), i + columns)));
        }
        return this;
    }

    /**
     * Comprueba que la acción, con su prefijo de versión, cabe en los 64 bytes de {@code callback_data}.
     *
     * @param button botón
     */
    private static void validate(Button button) {
        if (button.action != null
                && encode(button.action).getBytes(StandardCharsets.UTF_8).length > MAX_CALLBACK_BYTES) {
            throw new IllegalArgumentException("Acción demasiado larga: " + button.action);
        }
    }

    /**
     * Acción con el prefijo de versión, tal como se envía a Telegram.
     *
     * @param action acción sin prefijo
     * @return la acción codificada
     */
    static String encode(String action) {
        return VERSION + ":" + action;
    }

    /**
     * {@code true} si el teclado no tiene ninguna fila.
     *
     * @return {@code true} si está vacío
     */
    public boolean isEmpty() {
        return rows.isEmpty();
    }

    /**
     * Filas del teclado, tal como se añadieron (antes de repartirlas).
     *
     * @return las filas
     */
    public List<List<Button>> rows() {
        return rows;
    }

    /**
     * Lista {@code 0, 1, … n-1}.
     *
     * @param n tamaño
     * @return la lista
     */
    private static List<Integer> range(int n) {
        var list = new ArrayList<Integer>();
        for (int i = 0; i < n; i++) {
            list.add(i);
        }
        return list;
    }

    /**
     * Representación JSON para {@code reply_markup}, con el texto de cada botón transformado por {@code label}.
     *
     * @param label transformación del texto de cada botón (p. ej. quitar emojis en lectura simplificada)
     * @return el objeto que se serializa como {@code reply_markup}
     */
    public Map<String, Object> markup(UnaryOperator<String> label) {
        var json = new ArrayList<List<Map<String, String>>>();
        for (int r = 0; r < rows.size(); r++) {
            List<Button> row = rows.get(r);
            var texts = row.stream().map(b -> label.apply(b.text)).toList();
            var parts = together.contains(r) || fits(texts) ? List.of(range(row.size())) : reflow(texts);
            for (List<Integer> part : parts) {
                var line = new ArrayList<Map<String, String>>();
                for (int i : part) {
                    Button b = row.get(i);
                    var button = new LinkedHashMap<String, String>();
                    button.put("text", texts.get(i));
                    if (b.url != null) {
                        button.put("url", b.url);
                    } else {
                        button.put("callback_data", encode(b.action));
                    }
                    line.add(button);
                }
                json.add(line);
            }
        }
        return Map.of("inline_keyboard", json);
    }
}
