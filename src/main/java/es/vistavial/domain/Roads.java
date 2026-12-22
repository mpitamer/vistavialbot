/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.domain;

import java.text.Normalizer;
import java.util.Comparator;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Utilidades para normalizar, clasificar y ordenar nombres de carreteras. */
public final class Roads {

    /** Grupo de vía usado en el menú de cámaras. */
    public enum Group {
        /** Autopistas y autovías: A-x, AP-x. */
        HIGHWAY,
        /** Carreteras nacionales: N-x. */
        NATIONAL,
        /** Resto: autonómicas, provinciales, accesos, etc. */
        OTHER
    }

    /** Prefijo, número (arábigo o romano) y resto del nombre. */
    private static final Pattern NAME = Pattern.compile("^([A-Z]+)-?([0-9]+|[IVXLCDM]+)?(.*)$");
    /** Separadores que no cuentan al comparar nombres: espacios, guiones y subrayados. */
    private static final Pattern SEPARATORS = Pattern.compile("[\\s–—_\\-]");
    /** Espacios en blanco. */
    private static final Pattern SPACES = Pattern.compile("\\s");
    /** Autopistas y autovías, sobre la clave: A6, AP7. */
    private static final Pattern HIGHWAY = Pattern.compile("AP?\\d.*");
    /** Nacionales, sobre la clave: N6, NVI. */
    private static final Pattern NATIONAL = Pattern.compile("N(\\d|[IVX]).*");
    /** Cifras romanas, en el orden de {@link #ROMAN_VALUES}. */
    private static final String ROMAN_DIGITS = "IVXLCDM";
    /** Valor de cada cifra de {@link #ROMAN_DIGITS}. */
    private static final int[] ROMAN_VALUES = {1, 5, 10, 50, 100, 500, 1000};
    /** Marcas diacríticas que deja la descomposición NFD (tildes, diéresis). */
    private static final Pattern MARKS = Pattern.compile("\\p{M}");

    /** Orden natural: A-1, A-2 … A-10, AP-7; N-I, N-II … N-VI, N-100. */
    public static final Comparator<String> NATURAL = Comparator.comparing(Roads::prefix)
            .thenComparingInt(Roads::numberOf)
            .thenComparing(Roads::key);

    /** Clase de utilidades: no se instancia. */
    private Roads() {
    }

    /**
     * Clave de comparación: mayúsculas, sin espacios ni guiones ({@code "a 6"} → {@code "A6"}).
     *
     * @param name nombre de la carretera; puede ser {@code null}
     * @return la clave, o cadena vacía
     */
    public static String key(String name) {
        return name == null ? "" : SEPARATORS.matcher(name.toUpperCase(Locale.ROOT)).replaceAll("");
    }

    /**
     * Grupo del menú de cámaras al que pertenece una carretera.
     *
     * @param name nombre de la carretera
     * @return el grupo
     */
    public static Group group(String name) {
        String k = key(name);
        if (HIGHWAY.matcher(k).matches()) {
            return Group.HIGHWAY;
        }
        if (NATIONAL.matcher(k).matches()) {
            return Group.NATIONAL;
        }
        return Group.OTHER;
    }

    /**
     * Separa un nombre en prefijo, número (arábigo o romano) y resto; {@code null} si no tiene esa forma.
     *
     * @param name nombre de la carretera
     * @return el resultado del patrón, o {@code null}
     */
    private static Matcher parts(String name) {
        Matcher m = NAME.matcher(SPACES.matcher(name.toUpperCase(Locale.ROOT)).replaceAll(""));
        return m.matches() ? m : null;
    }

    /**
     * Prefijo alfabético del nombre: «AP» en «AP-7».
     *
     * @param name nombre de la carretera
     * @return el prefijo, o la clave completa si el nombre no tiene la forma prefijo + número
     */
    private static String prefix(String name) {
        Matcher m = parts(name);
        return m == null ? key(name) : m.group(1);
    }

    /**
     * Número de la carretera para ordenar: «7» en «AP-7», 6 en «N-VI»; las que no tienen número, o tienen uno
     * absurdo de más de 9 cifras, van al final.
     *
     * @param name nombre de la carretera
     * @return el número, o {@link Integer#MAX_VALUE} si no tiene
     */
    private static int numberOf(String name) {
        Matcher m = parts(name);
        if (m == null || m.group(2) == null) {
            return Integer.MAX_VALUE;
        }
        String n = m.group(2);
        if (!Character.isDigit(n.charAt(0))) {
            return roman(n);
        }
        return n.length() > 9 ? Integer.MAX_VALUE : Integer.parseInt(n);
    }

    /**
     * Valor de un número romano (las letras desconocidas valen 0).
     *
     * @param s número romano en mayúsculas (p. ej. «VI»)
     * @return su valor
     */
    static int roman(String s) {
        int total = 0;
        int previous = 0;
        for (int i = s.length() - 1; i >= 0; i--) {
            int digit = ROMAN_DIGITS.indexOf(s.charAt(i));
            int v = digit < 0 ? 0 : ROMAN_VALUES[digit];
            total += v < previous ? -v : v;
            previous = Math.max(previous, v);
        }
        return total;
    }

    /**
     * Convierte un texto escrito todo en mayúsculas en uno con mayúscula inicial en cada palabra, más fácil
     * de leer (también para los lectores de pantalla): «PUERTO DE LA CRUZ» pasa a «Puerto de la Cruz».
     * Los artículos y preposiciones que no van al principio quedan en minúscula.
     * Un texto que ya tiene minúsculas solo se recorta.
     *
     * @param text texto; puede ser {@code null}
     * @return el texto convertido, o cadena vacía si es {@code null} o está en blanco
     */
    public static String titleCase(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        if (!text.equals(text.toUpperCase(Locale.ROOT))) {
            return text.strip();
        }
        return capitalizeWords(text.strip().toLowerCase(Locale.of("es")))
                .replace(" De ", " de ").replace(" Del ", " del ").replace(" La ", " la ")
                .replace(" Las ", " las ").replace(" Los ", " los ").replace(" Y ", " y ");
    }

    /**
     * Pone en mayúscula la primera letra de cada palabra: la del principio y la que sigue a un espacio,
     * guion, barra, paréntesis de apertura o apóstrofo.
     *
     * @param lower texto en minúsculas
     * @return el texto con las iniciales en mayúscula
     */
    private static String capitalizeWords(String lower) {
        var out = new StringBuilder(lower.length());
        boolean start = true;
        for (char c : lower.toCharArray()) {
            out.append(start ? Character.toUpperCase(c) : c);
            start = c == ' ' || c == '-' || c == '/' || c == '(' || c == '\'';
        }
        return out.toString();
    }

    /**
     * Minúsculas sin tildes, para comparar textos introducidos por el usuario.
     *
     * @param text texto; puede ser {@code null}
     * @return el texto normalizado, o cadena vacía
     */
    public static String fold(String text) {
        String decomposed = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFD);
        return MARKS.matcher(decomposed).replaceAll("").strip().toLowerCase(Locale.ROOT);
    }
}
