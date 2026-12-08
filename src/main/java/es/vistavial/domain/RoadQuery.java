/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.domain;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Consulta escrita por el usuario: carretera, punto kilométrico y, opcionalmente, sentido.
 *
 * <p>Acepta variantes como {@code A-6 km 20}, {@code a6 20}, {@code AP7 pk 300 decreciente} o
 * {@code N-I 101,5}.
 *
 * @param road      carretera normalizada con {@link Roads#key(String)}
 * @param pk        punto kilométrico
 * @param direction sentido pedido, o {@code null} si el usuario no lo indicó
 */
public record RoadQuery(String road, double pk, Direction direction) {

    /**
     * Carretera (letras y número, o «N» y número romano), PK opcionalmente precedido de «km» o «pk» y sentido
     * opcional.
     * El número de la carretera se lee entero (cuantificador posesivo): si no, {@code C-32} se partía en la
     * carretera C-3 y el PK 2.
     */
    private static final Pattern QUERY = Pattern.compile(
            "(?iu)^\\s*([a-zñ]{1,5}\\s*-?\\s*\\d++[a-z]?|n\\s*-?\\s*[ivx]{1,4})\\s*(?:,|\\s)?\\s*(?:(?:km|pk|p\\.k\\.)\\s*)?"
                    + "(\\d+(?:[.,]\\d+)?)\\s*(creciente|decreciente|ambos|ambas|\\+|-)?\\s*$");

    /**
     * Interpreta un texto escrito por el usuario.
     *
     * @param text texto escrito por el usuario (p. ej. «A-6 km 20 creciente»)
     * @return la consulta, o vacío si el texto no tiene la forma «carretera + PK»
     */
    public static Optional<RoadQuery> parse(String text) {
        if (text == null) {
            return Optional.empty();
        }
        var m = QUERY.matcher(text);
        if (!m.matches()) {
            return Optional.empty();
        }
        String dir = m.group(3);
        Direction direction = dir == null ? null
                : dir.equals("+") ? Direction.UP : dir.equals("-") ? Direction.DOWN : Direction.parse(dir);
        return Optional.of(new RoadQuery(Roads.key(m.group(1)), Double.parseDouble(m.group(2).replace(',', '.')),
                direction));
    }
}
