/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.adapters.telegram.Keyboard.Button;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.domain.Region;
import es.vistavial.domain.IncidentType;
import es.vistavial.domain.Roads;
import es.vistavial.ports.TrafficSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Incidencias: menú, provincias, carreteras, búsqueda y listas paginadas. */
final class IncidentScreens extends ScreenGroup {

    /**
     * Crea el grupo de pantallas sobre los servicios compartidos del bot.
     *
     * @param screens servicios compartidos y demás grupos de pantallas
     */
    IncidentScreens(Screens screens) {
        super(screens);
        on("inc", (ctx, a) -> incidentMenu(ctx));
        on("iprov", (ctx, a) -> provinces(ctx, Integer.parseInt(a[1])));
        on("iroads", (ctx, a) -> incidentRoads(ctx, Integer.parseInt(a[1])));
        on("ip", (ctx, a) -> incidents(ctx, "p", a[1], Integer.parseInt(a[2])));
        on("ir", (ctx, a) -> incidents(ctx, "r", a[1], Integer.parseInt(a[2])));
        on("iw", (ctx, a) -> incidents(ctx, "w", "", Integer.parseInt(a[1])));
        on("in", (ctx, a) -> incidents(ctx, "n", "", Integer.parseInt(a[1])));
        on("if", (ctx, a) -> incidents(ctx, "f", "", Integer.parseInt(a[1])));
        on("isearch", (ctx, a) -> {
            ctx.s.prompt = "incident-search";
            out.text(ctx.target, ctx.t.get("incidents.searchPrompt"), ScreenGroup.back(ctx, "inc"));
        });
    }

    /**
     * Menú de incidencias con el recuento por tipo.
     *
     * @param ctx contexto de la acción
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void incidentMenu(Ctx ctx) throws Exception {
        var t = ctx.t;
        var all = feeds.incidents();
        String text = t.get("incidents.menu", t.integer(all.size()), ctx.v.age(feeds.updated(TrafficSource.INCIDENTS)))
                + (all.isEmpty() ? "" : "\n" + ctx.v.breakdown(all));
        out.text(ctx.target, text, new Keyboard()
                .row(t.get("btn.byLocation"), "loc:inc", t.get("btn.winter"), "iw:0")
                .row(t.get("btn.byProvince"), "iprov:0", t.get("btn.byRoad"), "iroads:0")
                .row(t.get("btn.search"), "isearch")
                .add(backRow(ctx, "menu")));
    }

    /**
     * Provincias con incidencias, en orden alfabético español.
     *
     * @param ctx contexto de la acción
     * @param page página, desde 0
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void provinces(Ctx ctx, int page) throws Exception {
        var counts = new TreeMap<String, Integer>(java.text.Collator.getInstance(Locale.of("es")));
        feeds.incidents().stream().map(i -> Roads.titleCase(i.province())).filter(p -> !p.isBlank())
                .forEach(p -> counts.merge(p, 1, Integer::sum));
        var names = new ArrayList<>(counts.keySet());
        var buttons = page(names, page, 18).stream()
                .map(p -> Button.of(p + " (" + counts.get(p) + ")", "ip:" + Views.shorten(p, 40) + ":0"))
                .toList();
        var keyboard = new Keyboard().grid(buttons, 2);
        pager(ctx, keyboard, "iprov:", page, names.size(), 18);
        keyboard.add(backRow(ctx, "inc"));
        out.text(ctx.target, ctx.t.get("incidents.provinces", names.size()), keyboard);
    }

    /**
     * Carreteras con incidencias, de más a menos afectada.
     *
     * @param ctx contexto de la acción
     * @param page página, desde 0
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void incidentRoads(Ctx ctx, int page) throws Exception {
        Map<String, Long> counts = feeds.incidents().stream().filter(i -> !i.road().isBlank())
                .collect(Collectors.groupingBy(Incident::road, Collectors.counting()));
        var names = counts.keySet().stream()
                .sorted(Comparator.comparing((String r) -> -counts.get(r)).thenComparing(Roads.NATURAL))
                .toList();
        var buttons = page(names, page, 18).stream()
                .map(r -> Button.of(r + " (" + counts.get(r) + ")", "ir:" + Roads.key(r) + ":0"))
                .toList();
        var keyboard = new Keyboard().grid(buttons, 3);
        pager(ctx, keyboard, "iroads:", page, names.size(), 18);
        keyboard.add(backRow(ctx, "inc"));
        out.text(ctx.target, ctx.t.get("incidents.roads", names.size()), keyboard);
    }

    /**
     * Busca incidencias por carretera (nombre completo, como lo normaliza {@link Roads#key}) o, si no hay ninguna, por
     * provincia: sin distinguir tildes ni mayúsculas, basta una de las dos formas de un nombre doble o, desde tres
     * letras, el principio del nombre.
     *
     * @param ctx contexto de la acción
     * @param text texto escrito por el usuario
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void incidentSearch(Ctx ctx, String text) throws Exception {
        String key = Roads.key(text);
        if (!feeds.incidentsOnRoad(key).isEmpty()) {
            incidents(ctx, "r", key, 0);
            return;
        }
        String folded = Roads.fold(text);
        // Cada nombre distinto se compara una sola vez (unas 60 provincias entre miles de incidencias).
        var province = feeds.incidents().stream().map(Incident::province).filter(p -> !p.isBlank()).distinct()
                .filter(p -> sameProvince(p, text) || folded.length() >= 3 && Roads.fold(p).startsWith(folded))
                .findFirst().map(Roads::titleCase);
        if (province.isPresent()) {
            incidents(ctx, "p", province.get(), 0);
            return;
        }
        ctx.s.prompt = "incident-search";
        out.text(ctx.target, ctx.t.get("incidents.notFound", Views.html(Views.shorten(text, 40))), back(ctx, "inc"));
    }

    /**
     * Incidencia de vialidad invernal (nieve, hielo, cadenas).
     *
     * @param i incidencia
     * @return {@code true} si es de vialidad invernal
     */
    static boolean isWinter(Incident i) {
        return i.type() == IncidentType.WINTER
                || i.details().stream().anyMatch(d -> WINTER_CODES.matcher(d.toLowerCase(Locale.ROOT)).matches());
    }

    /** Códigos DATEX II de vialidad invernal; «ice» solo entero, para no confundirlo con «service» o «police». */
    private static final Pattern WINTER_CODES = Pattern.compile(".*(snow|chain|frost|icy|blackice|freezing).*|ice");

    /**
     * Lista paginada de incidencias.
     *
     * @param ctx contexto de la acción
     * @param mode {@code n} cerca de la última ubicación, {@code p} provincia, {@code r} carretera, {@code f} las que
     *             afectan a los favoritos; cualquier otro valor ({@code w}), vialidad invernal
     * @param filter provincia o carretera según {@code mode} (se ignora en los demás modos)
     * @param page página, desde 0
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void incidents(Ctx ctx, String mode, String filter, int page) throws Exception {
        var t = ctx.t;
        GeoPoint origin = mode.equals("n") ? ctx.s.location : null;
        if (mode.equals("n") && origin == null) {
            screens.nearby.askLocation(ctx, "near");
            return;
        }
        Listing listing = listing(ctx, mode, filter, origin);
        List<Incident> list = listing.incidents();
        Optional<Region> region = listing.region();
        Instant updated = feeds.incidentsUpdated(region.orElse(null));
        var lines = new ArrayList<String>();
        Instant published = feeds.incidentsPublished(region.orElse(null));
        lines.add(listing.title() + " · " + t.get("data.updated", ctx.v.age(published)));
        lines.add(ctx.v.levelLine(list, updated, "scope.none"));
        if (!list.isEmpty()) {
            lines.add(ctx.v.breakdown(list));
        }
        for (Incident i : page(list, page, 5)) {
            lines.add("");
            lines.add(ctx.v.incidentCard(i, origin));
        }
        lines.addAll(notes(ctx, mode, list.isEmpty(), region));
        var keyboard = new Keyboard();
        pager(ctx, keyboard, listing.pagePrefix(), page, list.size(), 5);
        if (mode.equals("r") && feeds.cameras().hasRoad(filter)) {
            keyboard.row(t.get("btn.roadCameras"), "road:" + filter);
        }
        keyboard.add(backRow(ctx, listing.back()));
        out.text(ctx.target, String.join("\n", lines), keyboard);
    }

    /**
     * Notas al pie de una lista de incidencias: que no hay ninguna y qué fuentes cubre la zona.
     *
     * @param ctx contexto de la acción
     * @param mode modo de la lista ({@code w} para los puertos de montaña)
     * @param empty la lista está vacía
     * @param region comunidad de la lista, si es de una sola
     * @return las líneas, cada una precedida de una en blanco
     */
    private static List<String> notes(Ctx ctx, String mode, boolean empty, Optional<Region> region) {
        var notes = new ArrayList<String>();
        if (empty) {
            notes.add("");
            notes.add(ctx.t.get(mode.equals("w") ? "incidents.noneWinter" : "incidents.none"));
        }
        if (region.isPresent()) {
            notes.add("");
            notes.add(ctx.t.get("coverage." + region.get().name()));
        } else if (mode.equals("w")) {
            notes.add("");
            notes.add(ctx.t.get("coverage.winter"));
        }
        return notes;
    }

    /**
     * Incidencias, título y botones de la lista {@code mode}.
     *
     * @param ctx contexto de la acción
     * @param mode modo de la lista (véase {@link #incidents})
     * @param filter provincia o carretera
     * @param origin última ubicación del usuario (modo {@code n})
     * @return la lista
     */
    private Listing listing(Ctx ctx, String mode, String filter, GeoPoint origin) {
        var t = ctx.t;
        return switch (mode) {
            case "n" -> new Listing(feeds.incidentsNear(origin, ctx.prefs.radiusKm()),
                    t.get("incidents.titleNear", ctx.prefs.radiusKm()), Region.of(origin), "in:", ctx.s.nearBack);
            case "p" -> new Listing(byImpact(feeds.incidents().stream().filter(i -> sameProvince(i.province(), filter))),
                    t.get("incidents.titleProvince", Views.html(filter)), Region.ofProvince(filter),
                    "ip:" + filter + ":", "iprov:0");
            case "r" -> {
                var list = feeds.incidentsOnRoad(filter).stream() // Índice por carretera: sin recorrer todo el parte.
                        .sorted(Comparator.comparingDouble(Incident::lowPk)).toList();
                String road = list.isEmpty() ? filter : list.getFirst().road();
                yield new Listing(list, t.get("incidents.titleRoad", Views.html(road)), Optional.empty(),
                        "ir:" + filter + ":", "iroads:0");
            }
            case "f" -> {
                var favorites = users.favorites(ctx.user);
                var cameras = feeds.cameras();
                yield new Listing(byImpact(feeds.incidents().stream()
                        .filter(i -> BotController.affectsAny(favorites, i, cameras))),
                        t.get("incidents.titleFavorites"), Optional.empty(), "if:", "favs:0");
            }
            default -> new Listing(byImpact(feeds.incidents().stream().filter(IncidentScreens::isWinter)),
                    t.get("incidents.titleWinter"), Optional.empty(), "iw:", "inc");
        };
    }

    /**
     * Ordena por {@link #byImpact()}.
     *
     * @param incidents incidencias
     * @return la lista ordenada
     */
    private static List<Incident> byImpact(Stream<Incident> incidents) {
        return incidents.sorted(byImpact()).toList();
    }

    /**
     * Orden de presentación: primero las de mayor impacto y, dentro de cada tipo, por carretera y PK.
     *
     * @return el comparador
     */
    static Comparator<Incident> byImpact() {
        return Comparator.comparing(Incident::type).thenComparing(Incident::road, Roads.NATURAL)
                .thenComparingDouble(Incident::lowPk);
    }

}
