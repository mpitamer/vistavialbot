/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.adapters.telegram.Keyboard.Button;
import es.vistavial.application.Corridor;
import es.vistavial.application.Municipalities;
import es.vistavial.domain.Camera;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Municipality;
import es.vistavial.domain.Region;
import es.vistavial.ports.TrafficSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Pantallas que parten de una ubicación: «Cerca de mí» (cámaras e incidencias cercanas a la ubicación enviada o a un
 * municipio), paneles de mensaje variable y rutas entre dos puntos.
 */
final class NearbyScreens extends ScreenGroup {

    /** Anchura, a cada lado, de la franja de una ruta. */
    static final double ROUTE_WIDTH_KM = 5;
    /** Municipios que se ofrecen como máximo cuando varios coinciden con el nombre buscado. */
    static final int MAX_MUNICIPALITIES = 8;

    /**
     * Crea el grupo de pantallas sobre los servicios compartidos del bot.
     *
     * @param screens servicios compartidos y demás grupos de pantallas
     */
    NearbyScreens(Screens screens) {
        super(screens);
    }

    // ================================================================ Ubicación

    /**
     * Pide una ubicación con un teclado de respuesta («Enviar mi ubicación», «Atrás», «Menú»).
     *
     * @param ctx contexto de la acción
     * @param purpose {@code near}, {@code accidents} (para los accidentes cercanos), {@code route-origin} o
     *                {@code route-destination}
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void askLocation(Ctx ctx, String purpose) throws Exception {
        ctx.s.prompt = purpose.equals("near") ? "" : purpose;
        String key = switch (purpose) {
            case "route-origin" -> "route.origin";
            case "route-destination" -> "route.destination";
            default -> "location.ask";
        };
        var label = plainFilter(ctx);
        var buttons = new ArrayList<Map<String, Object>>();
        if (!purpose.equals("route-destination")) {
            buttons.add(Map.of("text", label.apply(ctx.t.get("btn.sendLocation")), "request_location", true));
        }
        if (buttons.isEmpty()) {
            // Destino de la ruta: «Atrás» vuelve a elegir el origen.
            out.text(ctx.target.asNew(), ctx.t.get(key), back(ctx, "route"));
            return;
        }
        if (purpose.equals("route-origin")) {
            ctx.s.locationBack = "menu";
        }
        // Un teclado de respuesta no admite botones en línea: «Atrás» y «Menú» se añaden como botones de texto.
        var keyboard = List.of(buttons, List.<Map<String, Object>>of(Map.of("text", label.apply(ctx.t.get("btn.back"))),
                Map.of("text", label.apply(ctx.t.get("btn.home")))));
        out.request(ctx.target.asNew(), ctx.t.get(key), Map.of("keyboard", keyboard,
                "resize_keyboard", true, "one_time_keyboard", true,
                "input_field_placeholder", ctx.t.get("location.placeholder")));
    }

    /**
     * Ubicación recibida, según la pregunta pendiente.
     *
     * @param ctx contexto de la acción
     * @param point ubicación recibida
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void location(Ctx ctx, GeoPoint point) throws Exception {
        location(ctx, point, ctx.s.prompt);
    }

    /**
     * Ubicación recibida: origen o destino de una ruta, accidentes cercanos o, por defecto, búsqueda de lo que hay
     * cerca.
     *
     * @param ctx contexto de la acción
     * @param point ubicación recibida
     * @param prompt pregunta pendiente de la sesión
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void location(Ctx ctx, GeoPoint point, String prompt) throws Exception {
        ctx.s.prompt = "";
        switch (prompt) {
            case "route-origin" -> {
                ctx.s.routeOrigin = point;
                askLocation(ctx, "route-destination");
            }
            case "route-destination" -> {
                if (ctx.s.routeOrigin == null) {
                    routeStart(ctx);
                } else {
                    route(ctx, new Corridor(ctx.s.routeOrigin, point, ROUTE_WIDTH_KM));
                }
            }
            case "accidents" -> {
                ctx.s.location = point;
                ctx.s.locationName = null;
                screens.accidents.list(ctx, "n", "", 0);
            }
            default -> {
                ctx.s.location = point;
                ctx.s.locationName = null;
                nearby(ctx, point);
            }
        }
    }

    // ================================================================ Municipios

    /**
     * Busca un municipio por su nombre y muestra lo que hay cerca de él. Si coinciden varios, se elige entre los más
     * poblados.
     *
     * @param ctx contexto de la acción
     * @param text nombre escrito por el usuario
     * @return {@code false} si no hay ningún municipio con ese nombre (no se muestra nada)
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    boolean municipality(Ctx ctx, String text) throws Exception {
        var found = Municipalities.spain().search(text);
        if (found.isEmpty()) {
            return false;
        }
        if (found.size() == 1) {
            nearMunicipality(ctx, found.getFirst());
            return true;
        }
        var keyboard = new Keyboard();
        found.stream().limit(MAX_MUNICIPALITIES).forEach(m -> keyboard.row(m.label(), "mun:" + m.code()));
        keyboard.row(ctx.t.get("btn.home"), "menu");
        String query = Views.html(Views.shorten(text.strip(), 40));
        out.text(ctx.target, found.size() > MAX_MUNICIPALITIES
                ? ctx.t.get("municipality.many", query, found.size(), MAX_MUNICIPALITIES)
                : ctx.t.get("municipality.choose", query, found.size()), keyboard);
        return true;
    }

    /**
     * Lo que hay cerca del municipio elegido entre varios (botón {@code mun:<código INE>}).
     *
     * @param ctx contexto de la acción
     * @param code código INE del municipio
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void municipalityByCode(Ctx ctx, String code) throws Exception {
        var m = Municipalities.spain().get(code);
        if (m.isPresent()) {
            nearMunicipality(ctx, m.get());
        } else {
            screens.menu.menu(ctx);
        }
    }

    /**
     * Respuesta a {@code /cerca} con un nombre que no es ningún municipio.
     *
     * @param ctx contexto de la acción
     * @param text nombre escrito por el usuario
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void municipalityNotFound(Ctx ctx, String text) throws Exception {
        out.text(ctx.target, ctx.t.get("municipality.notFound", Views.html(Views.shorten(text.strip(), 40))),
                new Keyboard().row(ctx.t.get("btn.near"), "loc", ctx.t.get("btn.home"), "menu"));
    }

    /**
     * Guarda el municipio como última ubicación de la sesión y muestra lo que hay cerca.
     *
     * @param ctx contexto de la acción
     * @param m municipio
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void nearMunicipality(Ctx ctx, Municipality m) throws Exception {
        ctx.s.location = m.point();
        ctx.s.locationName = m.label();
        nearby(ctx, m.point());
    }

    /**
     * Resumen de lo que hay cerca de un punto: semáforo, incidencias por tipo y cámaras más cercanas.
     *
     * @param ctx contexto de la acción
     * @param point punto consultado
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void nearby(Ctx ctx, GeoPoint point) throws Exception {
        if (!catalogReady(ctx)) {
            return;
        }
        var t = ctx.t;
        int radius = ctx.prefs.radiusKm();
        var cameras = feeds.cameras().closest(point, ctx.prefs.cameraCount(), ctx.prefs.direction());
        var incidents = feeds.incidentsNear(point, radius);
        screens.cameras.albumAction(ctx, cameras, 0); // Lista del botón de álbum (con su versión).
        ctx.s.nearCameras = cameras;
        ctx.s.nearSeq++;
        ctx.s.albumBack = "near";
        ctx.s.nearBack = "near";
        var lines = new ArrayList<String>();
        Instant updated = feeds.incidentsUpdated(Region.of(point).orElse(null));
        Instant published = feeds.incidentsPublished(Region.of(point).orElse(null));
        lines.add(ctx.s.locationName == null || !point.equals(ctx.s.location)
                ? t.get("near.title", ctx.v.age(published))
                : t.get("near.titlePlace", ctx.v.age(published), Views.html(ctx.s.locationName)));
        lines.add(ctx.v.levelLine(incidents, updated, "scope.radius", radius));
        if (!incidents.isEmpty()) {
            lines.add(ctx.v.breakdown(incidents));
        }
        // En Cataluña y el País Vasco los datos son de sus organismos: se explica qué funciona distinto.
        Region.of(point).ifPresent(r -> lines.add(t.get("coverage." + r.name())));
        lines.add("");
        lines.add(t.get("near.cameras"));
        var keyboard = new Keyboard();
        for (Camera c : cameras) {
            // Ya están ordenadas de más cerca a más lejos: no hace falta numerarlas.
            String distance = t.get("distance.km", t.number(point.distanceKm(c.point())));
            keyboard.row(ctx.v.cameraButton(c) + " · " + distance, "cam:" + c.id());
        }
        if (cameras.isEmpty()) {
            lines.add(t.get("near.none"));
        }
        var row = new ArrayList<Button>();
        if (cameras.size() > 1) {
            row.add(Button.of(t.get("btn.album", cameras.size()), screens.cameras.albumAction(ctx, cameras, 0)));
        }
        if (!incidents.isEmpty()) {
            row.add(Button.of(t.get("btn.nearIncidents", incidents.size()), "in:0"));
        }
        keyboard.add(row);
        if (!cameras.isEmpty()) {
            keyboard.row(t.get("btn.saveToGroup"), "ng:" + ctx.s.nearSeq);
        }
        keyboard.row(t.get("btn.panels"), "panels", t.get("btn.home"), "menu");
        out.text(ctx.target, String.join("\n", lines), keyboard);
    }

    /**
     * Paneles de mensaje variable con texto activo cerca.
     *
     * @param ctx contexto de la acción
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void panels(Ctx ctx) throws Exception {
        if (ctx.s.location == null) {
            askLocation(ctx, "near");
            return;
        }
        var list = feeds.panelsNear(ctx.s.location, Math.max(ctx.prefs.radiusKm(), 10), 8);
        var body = new StringBuilder(ctx.t.get("panels.title", ctx.v.age(feeds.updated(TrafficSource.PANELS))));
        if (list.isEmpty()) {
            body.append("\n\n").append(ctx.t.get("panels.none"));
        }
        list.forEach(p -> body.append("\n\n").append(ctx.v.panel(p)));
        Region.of(ctx.s.location).ifPresent(r -> body.append("\n\n").append(ctx.t.get("panels." + r.name())));
        out.text(ctx.target, body.toString(), back(ctx, ctx.s.nearBack));
    }

    // ================================================================ Ruta

    /**
     * Inicia una ruta pidiendo el origen.
     *
     * @param ctx contexto de la acción
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void routeStart(Ctx ctx) throws Exception {
        if (!catalogReady(ctx)) {
            return;
        }
        ctx.s.routeOrigin = null;
        askLocation(ctx, "route-origin");
        ctx.s.prompt = "route-origin";
    }

    /**
     * Resultado de una ruta: incidencias y una muestra de cámaras repartida a lo largo del recorrido.
     *
     * @param ctx contexto de la acción
     * @param corridor corredor de la ruta
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void route(Ctx ctx, Corridor corridor) throws Exception {
        var t = ctx.t;
        ctx.s.routeOrigin = null;
        ctx.s.lastRoute = corridor;
        var cameras = corridor.filter(feeds.cameras().all());
        var incidents = corridor.incidents(feeds.incidents()); // También los tramos que cruzan el recorrido.
        screens.cameras.albumAction(ctx, cameras, 0); // Lista del botón de álbum (con su versión).
        ctx.s.albumBack = "rres";
        var lines = new ArrayList<String>();
        lines.add(t.get("route.result", t.number(corridor.lengthKm()), cameras.size()));
        lines.add(ctx.v.levelLine(incidents, feeds.updated(TrafficSource.INCIDENTS), "scope.route"));
        incidents.stream().sorted(IncidentScreens.byImpact()).limit(6).forEach(i -> lines.add(ctx.v.incidentShort(i)));
        if (incidents.size() > 6) {
            lines.add(t.get("caption.more", incidents.size() - 6));
        }
        lines.add("");
        lines.add(t.get("route.note"));
        var keyboard = new Keyboard().grid(sample(cameras, 8).stream()
                .map(c -> Button.of(ctx.v.cameraButton(c), "cam:" + c.id())).toList(), 2);
        if (!cameras.isEmpty()) {
            keyboard.row(t.get("btn.album", Math.min(10, cameras.size())), screens.cameras.albumAction(ctx, cameras, 0));
        }
        keyboard.row(t.get("btn.newRoute"), "route", t.get("btn.home"), "menu");
        out.text(ctx.target, String.join("\n", lines), keyboard);
    }

    /**
     * Hasta {@code n} elementos repartidos uniformemente a lo largo de la lista.
     *
     * @param <T> tipo de los elementos
     * @param list lista completa
     * @param n número máximo de elementos
     * @return la muestra, en el orden de la lista (la lista entera si no tiene más de {@code n})
     */
    static <T> List<T> sample(List<T> list, int n) {
        if (list.size() <= n) {
            return list;
        }
        var picked = new LinkedHashSet<T>();
        for (int i = 0; i < n; i++) {
            picked.add(list.get((int) Math.round(i * (list.size() - 1) / (double) (n - 1))));
        }
        return List.copyOf(picked);
    }

    /**
     * Atiende los botones de este grupo de pantallas (véase la tabla de acciones de {@link BotController}).
     *
     * @param ctx contexto de la acción
     * @param a acción partida por {@code :}; {@code a[0]} es su prefijo
     * @return {@code true} si la acción es de este grupo y se ha atendido
     * @throws Exception si Telegram rechaza el envío, falla la red o la acción está mal formada
     */
    @Override
    boolean action(Ctx ctx, String[] a) throws Exception {
        switch (a[0]) {
            case "loc" -> {
                ctx.s.locationBack = a.length > 1 ? String.join(":", List.of(a).subList(1, a.length)) : "menu";
                askLocation(ctx, "near");
            }
            case "near" -> {
                if (ctx.s.location == null) {
                    askLocation(ctx, "near");
                } else {
                    nearby(ctx, ctx.s.location);
                }
            }
            case "mun" -> municipalityByCode(ctx, a[1]);
            case "panels" -> panels(ctx);
            case "route" -> routeStart(ctx);
            case "rres" -> {
                if (ctx.s.lastRoute == null) {
                    routeStart(ctx);
                } else {
                    route(ctx, ctx.s.lastRoute);
                }
            }
            default -> {
                return false;
            }
        }
        return true;
    }
}
