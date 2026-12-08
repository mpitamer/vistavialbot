/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.application.CameraCatalog;
import es.vistavial.domain.Incident;
import es.vistavial.ports.TrafficSource;
import java.util.ArrayList;

/** Pantallas generales: bienvenida, menú principal, ayuda, estadísticas y confirmación del modo acompañante. */
final class MenuScreens extends ScreenGroup {

    /**
     * Crea el grupo de pantallas sobre los servicios compartidos del bot.
     *
     * @param screens servicios compartidos y demás grupos de pantallas
     */
    MenuScreens(Screens screens) {
        super(screens);
    }

    /**
     * Bienvenida con el aviso de uso responsable, que hay que aceptar antes de usar el bot.
     *
     * @param ctx contexto de la acción
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void welcome(Ctx ctx) throws Exception {
        out.text(ctx.target, ctx.t.get("welcome"), new Keyboard().row(ctx.t.get("btn.accept"), "accept"));
    }

    /**
     * Menú principal con el estado de los datos. El botón «Accidentes» indica cuántos hay vigentes en toda España
     * ({@link Incident#accident}); contarlos recorre el parte entero, pero cuesta menos de 0,1 ms con unas mil
     * incidencias.
     *
     * @param ctx contexto de la acción
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void menu(Ctx ctx) throws Exception {
        var t = ctx.t;
        var text = new StringBuilder(t.get("menu.title"));
        CameraCatalog catalog = feeds.cameras();
        if (catalog.size() > 0) {
            text.append("\n").append(t.get("menu.status", t.integer(catalog.size()),
                    t.integer(feeds.incidents().size()), ctx.v.age(feeds.updated(TrafficSource.INCIDENTS))));
        } else {
            text.append("\n").append(t.get("menu.loading"));
        }
        text.append("\n\n").append(t.get("menu.hint"));
        long accidents = feeds.incidents().stream().filter(Incident::accident).count();
        var keyboard = new Keyboard()
                .row(t.get("btn.cameras"), "types", t.get("btn.near"), "loc")
                .row(t.get("btn.incidents"), "inc", accidents == 0 ? t.get("btn.accidents")
                        : t.get("btn.accidentsCount", t.integer(accidents)), "acc")
                .row(t.get("btn.winter"), "iw:0", t.get("btn.favorites"), "favs:0")
                .row(t.get("btn.alerts"), "alerts", t.get("btn.route"), "route")
                .row(t.get("btn.settings"), "set", t.get("btn.help"), "help");
        out.text(ctx.target, text.toString(), keyboard);
    }

    /**
     * Pantalla de ayuda.
     *
     * @param ctx contexto de la acción
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void help(Ctx ctx) throws Exception {
        out.text(ctx.target, ctx.t.get("help", screens.botUsername), home(ctx));
    }

    /**
     * Estadísticas de uso y estado de cada fuente (solo administradores).
     *
     * @param ctx contexto de la acción
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void stats(Ctx ctx) throws Exception {
        long[] totals = users.totals();
        var lines = new ArrayList<String>();
        lines.add(ctx.t.get("admin.stats", totals[0], totals[1], totals[2], totals[3], images.cached()));
        for (var status : feeds.status().values()) {
            lines.add((status.healthy() ? "✅ " : "⚠️ ") + "<b>" + Views.html(status.name()) + "</b> · " + status.records()
                    + " · " + ctx.v.age(status.updated())
                    + (status.lastError().isEmpty() ? "" : "\n   <i>" + Views.html(status.lastError()) + "</i>"));
        }
        out.text(ctx.target, String.join("\n", lines), home(ctx));
    }

    /**
     * El usuario se desplaza: antes de enviar imágenes se le pide que confirme que viaja como acompañante. Si lo
     * confirma, se ejecuta {@code pendingAction} (la acción que había pedido).
     *
     * @param ctx contexto de la acción
     * @param pendingAction acción que se ejecuta si confirma
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void askPassenger(Ctx ctx, String pendingAction) throws Exception {
        ctx.s.pending = pendingAction;
        out.text(ctx.target.photo() ? ctx.target.asNew() : ctx.target, ctx.t.get("passenger.ask"), new Keyboard()
                .row(ctx.t.get("btn.passenger"), "pax")
                .row(ctx.t.get("btn.back"), ctx.s.albumBack, ctx.t.get("btn.home"), "menu"));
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
            case "menu" -> menu(ctx);
            case "help" -> help(ctx);
            case "noop" -> ctx.toast = ctx.t.get("toast.page"); // Indicador de página.
            default -> {
                return false;
            }
        }
        return true;
    }
}
