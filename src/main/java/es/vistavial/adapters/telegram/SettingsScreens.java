/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.adapters.telegram.Keyboard.Button;
import es.vistavial.adapters.telegram.Messenger.Target;
import es.vistavial.domain.Direction;
import es.vistavial.ports.UserRepository.Setting;
import java.util.List;
import java.util.function.Function;

/** Ajustes: radio, número de cámaras, sentido preferido, avisos, idioma y lectura simplificada. */
final class SettingsScreens extends ScreenGroup {

    /** Opciones del radio de búsqueda, en km. */
    private static final List<Integer> RADII = List.of(5, 10, 25, 50, 100);
    /** Opciones del número de cámaras cercanas. */
    private static final List<Integer> COUNTS = List.of(1, 3, 5, 10);

    /**
     * Crea el grupo de pantallas sobre los servicios compartidos del bot.
     *
     * @param screens servicios compartidos y demás grupos de pantallas
     */
    SettingsScreens(Screens screens) {
        super(screens);
    }

    /**
     * Pantalla de ajustes: cada botón muestra el valor actual y abre una pantalla con la explicación y las opciones
     * (radio, cámaras, sentido) o cambia el ajuste directamente (avisos, idioma, lectura simplificada). Ningún botón
     * es un simple título, para que todo lo que parece pulsable haga algo.
     *
     * @param ctx contexto de la acción
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void settings(Ctx ctx) throws Exception {
        var t = ctx.t;
        var p = ctx.prefs;
        String text = t.get("settings.title") + "\n" + t.get("settings.hint")
                + (ctx.passenger() ? "\n" + t.get("settings.passenger") : "");
        var keyboard = new Keyboard()
                .row(t.get("settings.radius", p.radiusKm()), "setr")
                .row(t.get("settings.count", p.cameraCount()), "setc")
                .row(t.get("settings.direction", ctx.v.directionName(p.direction())), "setd")
                .row(t.get(p.warnings() ? "btn.warningsOn" : "btn.warningsOff"), p.warnings() ? "warnoff" : "warnon")
                .row(t.get(p.plainText() ? "btn.plainOn" : "btn.plainOff"), "plain")
                .row(t.get("btn.otherLanguage"), "lang:" + (t.language().equals("en") ? "es" : "en"));
        keyboard.add(back(ctx, "menu").rows().getFirst());
        out.text(ctx.target, text, keyboard);
    }

    /**
     * Pantalla de un ajuste con varias opciones: explicación y una fila de botones con la opción actual marcada.
     *
     * @param ctx contexto de la acción
     * @param kind ajuste: {@code r} radio, {@code c} número de cámaras, {@code d} sentido preferido
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void settingOptions(Ctx ctx, String kind) throws Exception {
        var t = ctx.t;
        var p = ctx.prefs;
        Function<Boolean, String> mark = ctx::mark;
        var keyboard = new Keyboard();
        String text;
        switch (kind) {
            case "r" -> {
                text = t.get("settings.radiusHelp");
                keyboard.add(RADII.stream()
                        .map(r -> Button.of(mark.apply(r == p.radiusKm()) + r + " km", "rad:" + r)).toList());
            }
            case "c" -> {
                text = t.get("settings.countHelp");
                keyboard.add(COUNTS.stream()
                        .map(c -> Button.of(mark.apply(c == p.cameraCount()) + c, "cnt:" + c)).toList());
            }
            default -> {
                text = t.get("settings.directionHelp");
                List.of(Direction.UP, Direction.DOWN, Direction.BOTH).forEach(d -> keyboard.row(
                        mark.apply(d == p.direction()) + ctx.v.direction(d), "pdir:" + d.name()));
            }
        }
        keyboard.add(back(ctx, "set").rows().getFirst());
        out.text(ctx.target, text, keyboard);
    }

    /**
     * Guarda un ajuste y vuelve a la pantalla de ajustes con una confirmación.
     *
     * @param ctx contexto de la acción
     * @param setting ajuste que se cambia
     * @param value valor nuevo, del tipo que espera el ajuste
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void updateSetting(Ctx ctx, Setting setting, Object value) throws Exception {
        users.update(ctx.user, setting, value);
        ctx.toast = ctx.t.get("toast.settingSaved");
        settings(new Ctx(screens, ctx.user, ctx.target, users.preferences(ctx.user), null));
    }

    /**
     * Activa o desactiva los avisos (sin efecto si ya estaban así). Al activarlos, las incidencias ya vigentes se dan por
     * avisadas: solo se notifican las nuevas.
     *
     * @param ctx contexto de la acción
     * @param enable {@code true} para activarlos
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void setWarnings(Ctx ctx, boolean enable) throws Exception {
        // Acción idempotente: pulsar dos veces «Desactivar avisos» (o un botón de un mensaje antiguo) siempre los deja
        // desactivados; nunca los vuelve a activar.
        if (enable && !ctx.prefs.warnings()) {
            // Las incidencias ya activas no se notifican: solo las que aparezcan a partir de ahora.
            var favorites = users.favorites(ctx.user);
            var cameras = feeds.cameras();
            feeds.incidents().stream().filter(i -> favorites.stream().anyMatch(f -> BotController.affects(f, i, cameras)))
                    .forEach(i -> users.markSent(ctx.user, AlertScheduler.warningKey(i)));
        }
        users.update(ctx.user, Setting.WARNINGS, enable);
        ctx.toast = ctx.t.get(enable ? "toast.warningsOn" : "toast.warningsOff");
        if (ctx.target.messageId() != 0 && !ctx.target.photo()) {
            settings(new Ctx(screens, ctx.user, ctx.target, users.preferences(ctx.user), null));
        }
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
            case "set" -> settings(ctx);
            case "setr" -> settingOptions(ctx, "r");
            case "setc" -> settingOptions(ctx, "c");
            case "setd" -> settingOptions(ctx, "d");
            case "rad" -> updateSetting(ctx, Setting.RADIUS, Integer.parseInt(a[1]));
            case "cnt" -> updateSetting(ctx, Setting.COUNT, Integer.parseInt(a[1]));
            case "pdir" -> updateSetting(ctx, Setting.DIRECTION, Direction.valueOf(a[1]));
            case "warnon" -> setWarnings(ctx, true);
            case "warnoff" -> setWarnings(ctx, false);
            // Botón de una versión anterior (alternaba el estado): se muestra el ajuste sin cambiarlo.
            case "warn" -> settings(ctx);
            case "lang" -> {
                users.update(ctx.user, Setting.LANGUAGE, a[1].equals("en") ? "en" : "es");
                settings(new Ctx(screens, ctx.user, ctx.target, users.preferences(ctx.user), null));
            }
            case "plain" -> {
                users.update(ctx.user, Setting.PLAIN_TEXT, !ctx.prefs.plainText());
                var updated = users.preferences(ctx.user);
                var target = new Target(ctx.target.chatId(), ctx.target.messageId(), ctx.target.photo(),
                        updated.plainText());
                settings(new Ctx(screens, ctx.user, target, updated, null));
            }

            default -> {
                return false;
            }
        }
        return true;
    }
}
