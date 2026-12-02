/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.adapters.telegram.Keyboard.Button;
import es.vistavial.application.Corridor;
import es.vistavial.domain.Camera;
import es.vistavial.domain.GeoPoint;
import es.vistavial.ports.TrafficSource;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Pantallas que parten de una ubicación: «Cerca de mí» (cámaras e incidencias cercanas), paneles de mensaje variable y
 * rutas entre dos puntos.
 */
final class NearbyScreens extends ScreenGroup {

    /** Anchura, a cada lado, de la franja de una ruta. */
    static final double ROUTE_WIDTH_KM = 5;

    /** Crea el grupo de pantallas sobre los servicios compartidos del bot. */
    NearbyScreens(Screens screens) {
        super(screens);
    }

    // ================================================================ Ubicación

    /**
     * Pide una ubicación con un teclado de respuesta («Enviar mi ubicación», «Atrás», «Menú»).
     *
     * @param purpose {@code near}, {@code route-origin} o {@code route-destination}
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

    /** Ubicación recibida, según la pregunta pendiente. */
    void location(Ctx ctx, GeoPoint point) throws Exception {
        location(ctx, point, ctx.s.prompt);
    }

    /** Ubicación recibida: origen o destino de una ruta o, por defecto, búsqueda de lo que hay cerca. */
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
            default -> {
                ctx.s.location = point;
                nearby(ctx, point);
            }
        }
    }

    /** Resumen de lo que hay cerca de un punto: semáforo, incidencias por tipo y cámaras más cercanas. */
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
        lines.add(t.get("near.title", ctx.v.age(feeds.updated(TrafficSource.INCIDENTS))));
        lines.add(ctx.v.levelLine(incidents, feeds.updated(TrafficSource.INCIDENTS), "scope.radius", radius));
        if (!incidents.isEmpty()) {
            lines.add(ctx.v.breakdown(incidents));
        }
        if (Views.outsideDgtCoverage(point)) {
            lines.add(t.get("coverage.notice"));
        }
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

    /** Paneles de mensaje variable con texto activo cerca. */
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
        out.text(ctx.target, body.toString(), back(ctx, ctx.s.nearBack));
    }

    // ================================================================ Ruta

    /** Inicia una ruta pidiendo el origen. */
    void routeStart(Ctx ctx) throws Exception {
        if (!catalogReady(ctx)) {
            return;
        }
        ctx.s.routeOrigin = null;
        askLocation(ctx, "route-origin");
        ctx.s.prompt = "route-origin";
    }

    /** Resultado de una ruta: incidencias y una muestra de cámaras repartida a lo largo del recorrido. */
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

    /** Hasta {@code n} elementos repartidos uniformemente a lo largo de la lista. */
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
}
