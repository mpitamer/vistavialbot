/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.adapters.telegram.Keyboard.Button;
import es.vistavial.ports.ImageProvider;
import es.vistavial.ports.TrafficSource;
import es.vistavial.ports.UserRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * Base de los grupos de pantallas: da acceso a los servicios del bot y reúne los elementos comunes a todas las
 * pantallas (la fila «‹ Atrás» / «🏠 Menú», la paginación y la comprobación de que el catálogo ya está cargado).
 */
abstract class ScreenGroup {

    /** Todas las pantallas, para pasar de un grupo a otro. */
    final Screens screens;
    /** Envío de mensajes a Telegram. */
    final Messenger out;
    /** Datos de tráfico. */
    final TrafficSource feeds;
    /** Persistencia de usuarios. */
    final UserRepository users;
    /** Imágenes de las cámaras. */
    final ImageProvider images;

    /**
     * Toma los servicios compartidos del bot.
     *
     * @param screens servicios compartidos y demás grupos de pantallas
     */
    ScreenGroup(Screens screens) {
        this.screens = screens;
        this.out = screens.out;
        this.feeds = screens.feeds;
        this.users = screens.users;
        this.images = screens.images;
    }

    /**
     * Atiende un botón si su acción es de este grupo. {@link BotController} pregunta a cada grupo por turno; los
     * prefijos no se repiten entre grupos, así que el orden no importa.
     *
     * @param ctx contexto de la acción
     * @param a acción partida por {@code :}; {@code a[0]} es su prefijo
     * @return {@code true} si la acción es de este grupo y se ha atendido
     * @throws Exception si Telegram rechaza el envío, falla la red o la acción está mal formada
     */
    abstract boolean action(Ctx ctx, String[] a) throws Exception;

    /**
     * Teclado con un único botón «🏠 Menú».
     *
     * @param ctx contexto de la acción
     * @return el teclado
     */
    static Keyboard home(Ctx ctx) {
        return new Keyboard().row(ctx.t.get("btn.home"), "menu");
    }

    /**
     * Fila estándar «‹ Atrás» (a {@code action}) y «🏠 Menú».
     *
     * @param ctx contexto de la acción
     * @param action acción del botón «Atrás»
     * @return el teclado
     */
    static Keyboard back(Ctx ctx, String action) {
        return new Keyboard().row(ctx.t.get("btn.back"), action, ctx.t.get("btn.home"), "menu");
    }

    /**
     * Comprueba que ya se descargó el catálogo de cámaras; si no, avisa al usuario y devuelve {@code false}.
     *
     * @param ctx contexto de la acción
     * @return {@code true} si el catálogo está disponible
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    boolean catalogReady(Ctx ctx) throws Exception {
        if (feeds.cameras().size() > 0) {
            return true;
        }
        out.text(ctx.target, ctx.t.get("catalog.loading"), home(ctx));
        return false;
    }

    /**
     * Elementos de la página {@code page} (desde 0) con {@code size} elementos por página.
     *
     * @param <T> tipo de los elementos
     * @param list lista completa
     * @param page página, desde 0
     * @param size elementos por página
     * @return los elementos de la página (vacía si la página no existe)
     */
    static <T> List<T> page(List<T> list, int page, int size) {
        int from = Math.max(0, page) * size;
        return from >= list.size() ? List.of() : list.subList(from, Math.min(list.size(), from + size));
    }

    /**
     * Añade la fila de paginación si hay más de una página.
     *
     * @param ctx contexto de la acción
     * @param keyboard teclado al que se añade la fila
     * @param prefix acción de las páginas, a la que se añade el número de página
     * @param page página actual, desde 0
     * @param total número total de elementos
     * @param size elementos por página
     */
    static void pager(Ctx ctx, Keyboard keyboard, String prefix, int page, int total, int size) {
        int pages = (total + size - 1) / size;
        if (pages <= 1) {
            return;
        }
        // Solo los botones que llevan a algún sitio, y un indicador corto («2 de 5») que cabe en un tercio de fila.
        var row = new ArrayList<Button>();
        if (page > 0) {
            row.add(Button.of(ctx.t.get("btn.prevPage"), prefix + (page - 1)));
        }
        row.add(Button.of(ctx.t.get("page", page + 1, pages), "noop"));
        if (page + 1 < pages) {
            row.add(Button.of(ctx.t.get("btn.nextPage"), prefix + (page + 1)));
        }
        keyboard.add(row);
    }

    /**
     * Transformación de los textos de botones según la lectura simplificada del usuario.
     *
     * @param ctx contexto de la acción
     * @return la transformación (identidad si no usa lectura simplificada)
     */
    static UnaryOperator<String> plainFilter(Ctx ctx) {
        return ctx.prefs.plainText() ? Messenger::plainLabel : s -> s;
    }
}
