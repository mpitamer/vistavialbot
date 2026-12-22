/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.dgt;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * Limpieza de los textos que llegan de las fuentes de datos antes de mostrarlos.
 *
 * <p>Telegram convierte en enlace cualquier dirección o mención que aparezca en un mensaje, aunque el bot no
 * la haya
 * marcado como tal.
 * Un texto manipulado en origen podría así enviar a los usuarios a una página fraudulenta en nombre del bot.
 */
final class ExternalText {

    /** Caracteres máximos de un valor; el comentario más largo de los datos reales ronda los 330. */
    static final int MAX_LENGTH = 2_000;
    /** Bytes máximos de un nombre que forma parte de la acción de un botón (Telegram admite 64 en total). */
    static final int MAX_LABEL_BYTES = 36;
    /** Lo que se muestra en lugar de una dirección. */
    static final String REMOVED = "[enlace eliminado]";

    /** Direcciones con protocolo, {@code www.} o un dominio de uso habitual. */
    private static final Pattern LINK = Pattern.compile("(?iu)\\b(?:[a-z][a-z0-9+.-]*://|www\\.)\\S*"
            + "|(?<![\\p{L}\\p{N}])(?:[\\p{L}\\p{N}_-]+\\.)+(?:com|es|net|org|info|biz|eu|cat|eus|gal|io|me|co|app|dev"
            + "|xyz|top|online|site|shop|store|link|live|club|vip|icu|page|web|ru|cn|cc|tk|ly|to|gl)"
            + "(?![\\p{L}\\p{N}])(?:[/?#:]\\S*)?");
    /** Punto entre palabras sin espacio («PTE.SANTOS»): con un espacio deja de parecer un dominio. */
    private static final Pattern DOT = Pattern.compile("(?<=[\\p{L}\\p{N}])\\.(?=\\p{L}{2})");
    /** Dirección IP. */
    private static final Pattern IP = Pattern.compile("\\b\\d{1,3}(?:\\.\\d{1,3}){3}\\b\\S*");
    /** Arroba de una mención; los paneles usan «@H» como símbolo, y eso no lo es. */
    private static final Pattern MENTION = Pattern.compile("@(?=\\w{4})");
    /**
     * Caracteres de control e invisibles (los que cambian el sentido de lectura, por ejemplo), salvo
     * espacios.
     */
    private static final Pattern INVISIBLE = Pattern.compile("[\\p{Cc}\\p{Cf}&&[^\\s]]");

    /** Solo métodos estáticos. */
    private ExternalText() {
    }

    /**
     * Texto sin direcciones, menciones ni caracteres invisibles, y con una longitud razonable.
     *
     * @param text texto recibido
     * @return el texto limpio
     */
    static String clean(String text) {
        String visible = INVISIBLE.matcher(limit(text)).replaceAll("");
        if (visible.indexOf('.') < 0 && visible.indexOf('@') < 0 && !visible.contains("://")) {
            return visible;
        }
        String unlinked = IP.matcher(LINK.matcher(visible).replaceAll(REMOVED)).replaceAll(REMOVED);
        return MENTION.matcher(DOT.matcher(unlinked).replaceAll(". ")).replaceAll("@ ");
    }

    /**
     * Texto recortado a {@link #MAX_LENGTH}, sin más cambios (para identificadores y direcciones).
     *
     * @param text texto recibido
     * @return el texto, recortado si hace falta
     */
    static String limit(String text) {
        return text.length() <= MAX_LENGTH ? text : text.substring(0, MAX_LENGTH);
    }

    /**
     * Nombre de carretera o provincia que cabe en la acción de un botón: sin «:», que separa sus partes, y
     * con
     * {@link #MAX_LABEL_BYTES} como mucho.
     * Un nombre absurdo impediría mostrar la pantalla entera en la que apareciera.
     *
     * @param name nombre recibido
     * @return el nombre utilizable
     */
    static String label(String name) {
        String label = name.replace(':', ' ').strip();
        while (label.getBytes(StandardCharsets.UTF_8).length > MAX_LABEL_BYTES) {
            label = label.substring(0, label.offsetByCodePoints(label.length(), -1));
        }
        return label;
    }
}
