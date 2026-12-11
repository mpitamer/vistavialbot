/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.persistence;

import es.vistavial.ports.AccessPolicy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Lista negra y lista blanca de usuarios, en dos ficheros de texto con un identificador de Telegram por
 * línea.
 * Lo que va detrás de {@code #} es un comentario.
 *
 * <p>Un usuario de la lista negra no puede usar el bot.
 * Si la lista blanca tiene algún identificador, solo pueden usarlo los que figuran en ella; vacía, el bot
 * está abierto a todos.
 * Una lista blanca con líneas pero sin ningún identificador válido no deja entrar a nadie: se escribió para
 * restringir el bot.
 * La lista negra tiene prioridad.
 * Los ficheros se vuelven a leer cuando cambian, sin reiniciar el bot; si faltan, se crean con un ejemplo.
 */
public final class AccessLists implements AccessPolicy {

    /** Registro de la clase. */
    private static final Logger log = LoggerFactory.getLogger(AccessLists.class);

    /** Contenido inicial de la lista negra: solo comentarios, con un ejemplo. */
    static final List<String> BLACKLIST_TEMPLATE = List.of(
            "# Lista negra de Vista Vial: usuarios que NO pueden usar el bot.",
            "#",
            "# Escribe un identificador de Telegram por línea: es el número de la columna «Usuario» de",
            "# consultas.txt. Lo que va detrás de # es un comentario y no cuenta.",
            "# Los cambios se aplican sin reiniciar el bot. La lista negra tiene prioridad sobre la blanca.",
            "#",
            "# Ejemplo (quita la # del principio de la línea para activarlo):",
            "# 123456789   # Fulano, por uso indebido");
    /** Contenido inicial de la lista blanca: solo comentarios, con un ejemplo. */
    static final List<String> WHITELIST_TEMPLATE = List.of(
            "# Lista blanca de Vista Vial: si tiene algún identificador, SOLO esos usuarios pueden usar",
            "# el bot.",
            "# Mientras no tenga ninguno (solo comentarios, como ahora), el bot está abierto a todos.",
            "#",
            "# Escribe un identificador de Telegram por línea: es el número de la columna «Usuario» de",
            "# consultas.txt. Lo que va detrás de # es un comentario y no cuenta.",
            "# Los cambios se aplican sin reiniciar el bot.",
            "# También valen para los administradores (admin.ids): si usas la lista blanca, incluye tu",
            "# propio identificador.",
            "#",
            "# Ejemplo (quita la # del principio de la línea para activarlo):",
            "# 123456789   # Mi cuenta");

    /** Lista negra. */
    private final ListFile blacklist;
    /** Lista blanca. */
    private final ListFile whitelist;

    /**
     * Crea las listas y, si faltan, sus ficheros con un ejemplo.
     *
     * @param blacklist fichero de la lista negra
     * @param whitelist fichero de la lista blanca
     */
    public AccessLists(Path blacklist, Path whitelist) {
        this.blacklist = new ListFile(blacklist, BLACKLIST_TEMPLATE);
        this.whitelist = new ListFile(whitelist, WHITELIST_TEMPLATE);
    }

    @Override
    public boolean allows(long user) {
        if (blacklist.entries().ids().contains(user)) {
            return false;
        }
        Entries allowed = whitelist.entries();
        return !allowed.any() || allowed.ids().contains(user);
    }

    /**
     * Contenido de una lista.
     *
     * @param ids identificadores válidos
     * @param any {@code true} si hay alguna línea que no es comentario, sea válida o no
     */
    record Entries(Set<Long> ids, boolean any) {
        /** Lista sin ninguna línea. */
        static final Entries NONE = new Entries(Set.of(), false);
    }

    /**
     * Lee los identificadores de una lista: uno por línea, sin lo que va detrás de {@code #}.
     * Las líneas que no son un número se ignoran, y se quita la marca BOM que algunos editores ponen al
     * principio del fichero.
     *
     * @param lines líneas del fichero
     * @param file fichero, para el aviso de las líneas no válidas
     * @return los identificadores
     */
    static Entries parse(List<String> lines, Path file) {
        var ids = new HashSet<Long>();
        boolean any = false;
        for (int i = 0; i < lines.size(); i++) {
            String line = i == 0 && lines.get(0).startsWith("\uFEFF") ? lines.get(0).substring(1) : lines.get(i);
            int hash = line.indexOf('#');
            String value = (hash >= 0 ? line.substring(0, hash) : line).strip();
            if (value.isEmpty()) {
                continue;
            }
            any = true;
            try {
                ids.add(Long.parseLong(value));
            } catch (NumberFormatException e) {
                log.warn("{}: «{}» no es un identificador de Telegram; se ignora", file.getFileName(), value);
            }
        }
        return new Entries(Set.copyOf(ids), any);
    }

    /** Fichero de una lista, que se vuelve a leer cuando cambia su fecha de modificación. */
    private static final class ListFile {
        /** Fichero. */
        private final Path file;
        /** Fecha de modificación de lo leído. */
        private FileTime read;
        /** Contenido leído. */
        private Entries entries = Entries.NONE;

        /**
         * Crea el fichero con su plantilla si no existe.
         *
         * @param file fichero
         * @param template contenido inicial
         */
        ListFile(Path file, List<String> template) {
            this.file = file;
            if (Files.notExists(file)) {
                try {
                    Path dir = file.toAbsolutePath().getParent();
                    if (dir != null) {
                        Files.createDirectories(dir);
                    }
                    String text = String.join(System.lineSeparator(), template) + System.lineSeparator();
                    Files.writeString(file, text, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    log.warn("No se puede crear {}: {}", file, e.toString());
                }
            }
        }

        /**
         * Contenido de la lista, leído de nuevo si el fichero ha cambiado.
         * Si no se puede leer, se mantiene lo último leído.
         *
         * @return el contenido
         */
        synchronized Entries entries() {
            try {
                if (Files.notExists(file)) {
                    entries = Entries.NONE;
                    read = null;
                    return entries;
                }
                FileTime modified = Files.getLastModifiedTime(file);
                if (!modified.equals(read)) {
                    entries = parse(Files.readAllLines(file, StandardCharsets.UTF_8), file);
                    read = modified;
                }
            } catch (IOException e) {
                log.warn("No se puede leer {}: {}", file, e.toString());
            }
            return entries;
        }
    }
}
