/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.adapters.telegram.Keyboard.Button;
import es.vistavial.domain.Incident;
import es.vistavial.domain.Municipality;
import es.vistavial.domain.Region;
import es.vistavial.domain.Roads;
import es.vistavial.ports.ImageProvider;
import es.vistavial.ports.TrafficSource;
import es.vistavial.ports.UserRepository;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * Base de los grupos de pantallas: da acceso a los servicios del bot y reúne los elementos comunes a todas
 * las pantallas (la fila «‹ Atrás» / «🏠 Menú», la paginación y la comprobación de que el catálogo ya está
 * cargado).
 */
abstract class ScreenGroup {

    /** Favoritos que puede guardar cada usuario. */
    static final int MAX_FAVORITES = 200;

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

    /** Lo que hace un botón con su acción. */
    @FunctionalInterface
    interface Handler {
        /**
         * Atiende el botón.
         *
         * @param ctx contexto de la acción
         * @param a acción partida por {@code :}; {@code a[0]} es su prefijo
         * @throws Exception si Telegram rechaza el envío, falla la red o la acción está mal formada
         */
        void handle(Ctx ctx, String[] a) throws Exception;
    }

    /** Botones de este grupo, por prefijo de su acción. */
    private final Map<String, Handler> handlers = new HashMap<>();

    /**
     * Registra los botones de un prefijo. Cada grupo registra los suyos en su constructor.
     *
     * @param prefix prefijo de la acción ({@code a[0]})
     * @param handler lo que hace el botón
     * @throws IllegalStateException si el prefijo ya estaba registrado
     */
    final void on(String prefix, Handler handler) {
        if (handlers.putIfAbsent(prefix, handler) != null) {
            throw new IllegalStateException("Prefijo de botón repetido: " + prefix);
        }
    }

    /**
     * Prefijos que atiende este grupo.
     *
     * @return los prefijos, sin orden
     */
    final Set<String> prefixes() {
        return Set.copyOf(handlers.keySet());
    }

    /**
     * Atiende un botón si su acción es de este grupo.
     * {@link BotController} pregunta a cada grupo por turno; los prefijos no se repiten entre grupos (lo
     * comprueba una prueba), así que el orden no importa.
     *
     * @param ctx contexto de la acción
     * @param a acción partida por {@code :}; {@code a[0]} es su prefijo
     * @return {@code true} si la acción es de este grupo y se ha atendido
     * @throws Exception si Telegram rechaza el envío, falla la red o la acción está mal formada
     */
    final boolean action(Ctx ctx, String[] a) throws Exception {
        Handler handler = handlers.get(a[0]);
        if (handler == null) {
            return false;
        }
        handler.handle(ctx, a);
        return true;
    }

    /** Separador de los nombres dobles de provincia («Alacant/Alicante»). */
    private static final Pattern PROVINCE_HALVES = Pattern.compile("\\s*/\\s*");

    /**
     * Indica si dos nombres de provincia son la misma, sin distinguir tildes ni mayúsculas y aceptando
     * cualquiera de las dos mitades de un nombre doble: «Alicante», «ALACANT/ALICANTE» y «Alacant» son la
     * misma provincia.
     * Cada fuente escribe los nombres a su manera, y el usuario puede buscar por cualquiera de ellos.
     *
     * @param a un nombre
     * @param b otro nombre
     * @return {@code true} si coincide el nombre completo o alguna de sus mitades
     */
    static boolean sameProvince(String a, String b) {
        var names = provinceNames(a);
        return provinceNames(b).stream().anyMatch(names::contains);
    }

    /**
     * Formas normalizadas de un nombre de provincia: el nombre completo y, si es doble, cada mitad.
     *
     * @param province nombre tal como se publica o se escribe
     * @return las formas normalizadas
     */
    private static List<String> provinceNames(String province) {
        String folded = Roads.fold(province);
        var names = new ArrayList<String>();
        names.add(folded);
        names.addAll(List.of(PROVINCE_HALVES.split(folded)));
        return names;
    }

    /**
     * Pide elegir entre varios municipios que coinciden con lo escrito: los
     * {@link NearbyScreens#MAX_MUNICIPALITIES} con más habitantes, cada uno con su botón.
     * Si hay más, el mensaje lo dice y sugiere escribir el nombre completo.
     *
     * @param ctx contexto de la acción
     * @param text lo que escribió el usuario
     * @param found municipios que coinciden, de más a menos habitantes
     * @param prefix prefijo de la acción de cada botón, que lleva después el código INE ({@code mun:},
     * {@code acm:})
     * @param lastRow última fila del teclado («Atrás», «Menú»…)
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void chooseMunicipality(Ctx ctx, String text, List<Municipality> found, String prefix, List<Button> lastRow)
            throws Exception {
        int max = NearbyScreens.MAX_MUNICIPALITIES;
        var keyboard = new Keyboard();
        found.stream().limit(max).forEach(m -> keyboard.row(m.label(), prefix + m.code()));
        keyboard.add(lastRow);
        String query = Views.html(Views.shorten(text.strip(), 40));
        out.text(ctx.target, found.size() > max ? ctx.t.get("municipality.many", query, found.size(), max)
                : ctx.t.get("municipality.choose", query, found.size()), keyboard);
    }

    /**
     * Lo que distingue cada lista de incidencias o de accidentes (cerca, por provincia, por carretera…).
     *
     * @param incidents elementos de la lista, ya ordenados
     * @param title título del mensaje
     * @param region comunidad cuyos datos publica su propio organismo (con su antigüedad y sus diferencias),
     * si la hay
     * @param pagePrefix acción de las páginas, a la que se añade el número
     * @param back acción del botón «Atrás»
     */
    record Listing(List<Incident> incidents, String title, Optional<Region> region, String pagePrefix,
            String back) {
    }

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
        return new Keyboard().add(backRow(ctx, action));
    }

    /**
     * Fila «‹ Atrás» (a {@code action}) y «🏠 Menú», para cerrar un teclado más largo.
     *
     * @param ctx contexto de la acción
     * @param action acción del botón «Atrás»
     * @return la fila
     */
    static List<Button> backRow(Ctx ctx, String action) {
        return List.of(Button.of(ctx.t.get("btn.back"), action), Button.of(ctx.t.get("btn.home"), "menu"));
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
        // Solo los botones que llevan a algún sitio, y un indicador corto («2 de 5») que cabe en un tercio de
        // fila.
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
