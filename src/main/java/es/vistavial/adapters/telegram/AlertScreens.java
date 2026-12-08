/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.adapters.telegram.Keyboard.Button;
import es.vistavial.adapters.telegram.Messenger.Target;
import es.vistavial.domain.Camera;
import es.vistavial.domain.Incident;
import es.vistavial.domain.Region;
import es.vistavial.ports.TrafficSource;
import es.vistavial.ports.UserRepository.Alarm;
import es.vistavial.ports.UserRepository.Favorite;
import es.vistavial.ports.UserRepository.Preferences;
import java.time.Instant;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Alertas programadas («Mi trayecto»): lista, creación en tres pasos (favoritos, días y hora) y entrega de las alertas
 * y de los avisos de incidencias graves que envía {@link AlertScheduler}.
 */
final class AlertScreens extends ScreenGroup {

    /** Hora escrita por el usuario: {@code 7:40}, {@code 07.40}, {@code 7h40}. */
    private static final Pattern CLOCK = Pattern.compile("^\\s*(\\d{1,2})[:.h]?(\\d{2})\\s*$");

    /**
     * Crea el grupo de pantallas sobre los servicios compartidos del bot.
     *
     * @param screens servicios compartidos y demás grupos de pantallas
     */
    AlertScreens(Screens screens) {
        super(screens);
    }

    /**
     * Lista de alertas programadas.
     *
     * @param ctx contexto de la acción
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void alerts(Ctx ctx) throws Exception {
        alerts(ctx, "");
    }

    /**
     * Lista de alertas; {@code notice} es una línea de confirmación opcional al principio.
     *
     * @param ctx contexto de la acción
     * @param notice línea de confirmación, o {@code null}
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void alerts(Ctx ctx, String notice) throws Exception {
        var t = ctx.t;
        var alarms = users.alarms(ctx.user);
        var favorites = users.favorites(ctx.user).stream().collect(Collectors.toMap(Favorite::id, Favorite::label));
        var lines = new ArrayList<String>();
        if (!notice.isEmpty()) {
            lines.add(notice);
        }
        // La explicación completa solo se muestra mientras no hay alertas.
        lines.add(t.get(alarms.isEmpty() ? "alerts.title" : "alerts.titleShort"));
        if (alarms.isEmpty()) {
            lines.add("");
            lines.add(t.get("alerts.none"));
        }
        var keyboard = new Keyboard();
        for (Alarm alarm : alarms) {
            String names = alarm.favorites().stream().map(favorites::get).filter(java.util.Objects::nonNull)
                    .map(Views::html).collect(Collectors.joining(", "));
            lines.add(t.get("alerts.item", alarm.clock(), ctx.v.days(alarm.days()), names));
            keyboard.row(t.get("btn.deleteAlarm", alarm.clock(), ctx.v.days(alarm.days())), "adel:" + alarm.id());
        }
        keyboard.row(t.get("btn.newAlarm"), "an");
        keyboard.add(back(ctx, "menu").rows().getFirst());
        out.text(ctx.target, String.join("\n", lines), keyboard);
    }

    /**
     * Paso 1 de una alerta nueva: elegir los favoritos (como mucho los 20 primeros).
     *
     * @param ctx contexto de la acción
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void alarmFavorites(Ctx ctx) throws Exception {
        alarmFavorites(ctx, 0);
    }

    /**
     * Paso 1 de una alerta nueva, en páginas de 10 favoritos (las marcas se conservan al cambiar de página).
     *
     * @param ctx contexto de la acción
     * @param page página, desde 0
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void alarmFavorites(Ctx ctx, int page) throws Exception {
        var t = ctx.t;
        var list = users.favorites(ctx.user);
        if (list.isEmpty()) {
            out.text(ctx.target, t.get("alerts.needFavorites"),
                    new Keyboard().row(t.get("btn.cameras"), "types").add(back(ctx, "alerts").rows().getFirst()));
            return;
        }
        var keyboard = new Keyboard();
        for (Favorite f : page(list, page, 10)) {
            boolean on = ctx.s.alarmFavorites.contains(f.id());
            keyboard.row((on ? ctx.mark(true) : "⬜ ") + Views.shorten(f.label(), 50), "at:" + f.id() + ":" + page);
        }
        pager(ctx, keyboard, "afp:", page, list.size(), 10);
        if (!ctx.s.alarmFavorites.isEmpty()) {
            keyboard.row(t.get("btn.continue"), "ad");
        }
        keyboard.add(back(ctx, "alerts").rows().getFirst());
        out.text(ctx.target, t.get("alerts.step1"), keyboard);
    }

    /**
     * Marca o desmarca un favorito para la alerta en preparación.
     *
     * @param ctx contexto de la acción
     * @param id identificador del favorito
     * @param page página que se está mostrando
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void toggleAlarmFavorite(Ctx ctx, long id, int page) throws Exception {
        var selected = new ArrayList<>(ctx.s.alarmFavorites);
        if (!selected.remove(id)) {
            selected.add(id);
        }
        ctx.s.alarmFavorites = List.copyOf(selected);
        alarmFavorites(ctx, page);
    }

    /**
     * Paso 2: elegir los días, con opciones rápidas o días sueltos.
     *
     * @param ctx contexto de la acción
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void alarmDays(Ctx ctx) throws Exception {
        var t = ctx.t;
        if (ctx.s.alarmFavorites.isEmpty()) {
            alarmFavorites(ctx);
            return;
        }
        var keyboard = new Keyboard()
                .row(t.get("days.work"), "ady:12345", t.get("days.all"), "ady:1234567")
                .row(t.get("days.weekend"), "ady:67");
        var custom = new ArrayList<Button>();
        for (char day = '1'; day <= '7'; day++) {
            boolean on = ctx.s.alarmDays.indexOf(day) >= 0;
            custom.add(Button.of(ctx.mark(on).strip() + t.get("day.short." + day), "adt:" + day));
        }
        keyboard.add(custom);
        if (!ctx.s.alarmDays.isEmpty()) {
            keyboard.row(t.get("btn.continueDays", ctx.v.days(ctx.s.alarmDays)), "atime");
        }
        keyboard.add(back(ctx, "an").rows().getFirst());
        out.text(ctx.target, t.get("alerts.step2"), keyboard);
    }

    /**
     * Marca o desmarca un día (1 = lunes … 7 = domingo).
     *
     * @param ctx contexto de la acción
     * @param day día ISO, de {@code "1"} a {@code "7"}
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void toggleAlarmDay(Ctx ctx, String day) throws Exception {
        var days = new TreeSet<Character>();
        ctx.s.alarmDays.chars().forEach(c -> days.add((char) c));
        char d = day.charAt(0);
        if (!days.remove(d)) {
            days.add(d);
        }
        ctx.s.alarmDays = days.stream().map(String::valueOf).collect(Collectors.joining());
        alarmDays(ctx);
    }

    /**
     * Horas frecuentes para elegir con un toque.
     *
     * @param ctx contexto de la acción
     * @return el teclado
     */
    Keyboard alarmTimeKeyboard(Ctx ctx) {
        var buttons = new ArrayList<Button>();
        for (String time : List.of("06:30", "07:00", "07:30", "08:00", "08:30", "09:00", "14:00", "18:00")) {
            buttons.add(Button.of(time, "atm:" + time));
        }
        return new Keyboard().grid(buttons, 4).add(back(ctx, "ad").rows().getFirst());
    }

    /**
     * Paso 3: elegir la hora con un botón o escribirla.
     *
     * @param ctx contexto de la acción
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void alarmTime(Ctx ctx) throws Exception {
        if (ctx.s.alarmFavorites.isEmpty() || ctx.s.alarmDays.isEmpty()) {
            alarmDays(ctx);
            return;
        }
        ctx.s.prompt = "alarm-time";
        out.text(ctx.target, ctx.t.get("alerts.step3", ctx.v.days(ctx.s.alarmDays)), alarmTimeKeyboard(ctx));
    }

    /**
     * Crea la alerta en preparación a la hora indicada.
     *
     * @param ctx contexto de la acción
     * @param text hora en formato de 24 horas ({@code 7:40}, {@code 07.40}, {@code 7h40})
     * @return {@code false} si la hora no es válida o falta algún paso
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    boolean createAlarm(Ctx ctx, String text) throws Exception {
        var m = CLOCK.matcher(text);
        if (!m.matches() || ctx.s.alarmFavorites.isEmpty() || ctx.s.alarmDays.isEmpty()) {
            return false;
        }
        LocalTime time;
        try {
            time = LocalTime.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
        } catch (RuntimeException e) {
            return false;
        }
        String clockText = time.format(DateTimeFormatter.ofPattern("HH:mm"));
        users.addAlarm(ctx.user, clockText, ctx.s.alarmDays, ctx.s.alarmFavorites);
        ctx.toast = ctx.t.get("toast.alarmCreated");
        String days = ctx.v.days(ctx.s.alarmDays);
        ctx.s.alarmFavorites = List.of();
        ctx.s.alarmDays = "";
        ctx.s.prompt = "";
        alerts(ctx, ctx.t.get("alerts.created", clockText, days));
        return true;
    }

    /**
     * Entrega una alerta programada en dos partes, resumen y álbum, para poder reintentar solo la que falle.
     *
     * @param alarm alerta que se entrega
     * @param summarySent el resumen ya se envió en un intento anterior: solo se envía el álbum
     * @param onSummary   se ejecuta en cuanto Telegram acepta el resumen (para registrarlo)
     * @throws Exception si Telegram rechaza el envío o falla la red (la entrega se reintentará)
     */
    void deliverAlarm(Alarm alarm, boolean summarySent, Runnable onSummary) throws Exception {
        Preferences prefs = users.preferences(alarm.user());
        var ctx = new Ctx(screens, alarm.user(), Target.fresh(alarm.user(), prefs.plainText()), prefs, null);
        var favorites = users.favorites(alarm.user()).stream().filter(f -> alarm.favorites().contains(f.id())).toList();
        var cameras = feeds.cameras();
        var affecting = feeds.incidents().stream()
                .filter(i -> favorites.stream().anyMatch(f -> BotController.affects(f, i, cameras)))
                .sorted(IncidentScreens.byImpact()).toList();
        var tripCameras = screens.favorites.expand(alarm.user(), alarm.favorites());
        var lines = new ArrayList<String>();
        lines.add(ctx.t.get("alerts.delivery", alarm.clock()));
        lines.add(ctx.v.levelLine(affecting, tripUpdated(tripCameras), "scope.trip"));
        affecting.stream().limit(5).forEach(i -> lines.add(ctx.v.incidentShort(i)));
        if (ctx.needsConsent()) {
            // En movimiento: se envía el resumen y las imágenes quedan a la espera de confirmar el modo acompañante.
            ctx.s.pending = "alalb:" + alarm.id();
            ctx.s.albumBack = "alerts";
            lines.add("");
            lines.add(ctx.t.get("passenger.ask"));
            out.text(ctx.target, String.join("\n", lines), new Keyboard()
                    .row(ctx.t.get("btn.passenger"), "pax")
                    .row(ctx.t.get("btn.alerts"), "alerts", ctx.t.get("btn.home"), "menu"));
            onSummary.run();
            return;
        }
        if (!summarySent) {
            out.text(ctx.target, String.join("\n", lines), null);
            onSummary.run();
        }
        ctx.s.albumBack = "alerts";
        screens.cameras.album(ctx, tripCameras, "alalb:" + alarm.id());
    }

    /**
     * Fecha de los datos de incidencias de un trayecto: la más antigua de las zonas que recorre (la DGT y, si pasa por
     * Cataluña o el País Vasco, la de su organismo), o {@code null} si de alguna no hay datos.
     *
     * @param cameras cámaras del trayecto
     * @return el instante, o {@code null}
     */
    private Instant tripUpdated(List<Camera> cameras) {
        var regions = new java.util.HashSet<Optional<Region>>();
        cameras.forEach(c -> regions.add(c.point() == null ? Optional.empty() : Region.of(c.point())));
        if (regions.isEmpty()) {
            regions.add(Optional.empty());
        }
        Instant oldest = null;
        for (Optional<Region> region : regions) {
            Instant updated = feeds.incidentsUpdated(region.orElse(null));
            if (updated == null) {
                return null;
            }
            oldest = oldest == null || updated.isBefore(oldest) ? updated : oldest;
        }
        return oldest;
    }

    /**
     * Envía un aviso de incidencias graves en los favoritos del usuario.
     *
     * @param user identificador de Telegram del usuario
     * @param incidents incidencias que se muestran con su ficha
     * @param escalated identificadores de las que ya se habían avisado y han empeorado (se señalan)
     * @param more      incidencias nuevas que no caben en el mensaje y se resumen como «… y N más»
     * @throws Exception si Telegram rechaza el envío o falla la red (el aviso se reintentará)
     */
    void deliverWarning(long user, List<Incident> incidents, Set<String> escalated, int more) throws Exception {
        Preferences prefs = users.preferences(user);
        var ctx = new Ctx(screens, user, Target.fresh(user, prefs.plainText()), prefs, null);
        var lines = new ArrayList<String>();
        // La antigüedad de la fuente más antigua de las incidencias avisadas (la DGT o la autonómica).
        Instant published = incidents.stream().map(feeds::incidentPublished).filter(java.util.Objects::nonNull)
                .min(Instant::compareTo).orElse(feeds.updated(TrafficSource.INCIDENTS));
        lines.add(ctx.t.get("warning.title") + " · " + ctx.t.get("data.updated", ctx.v.age(published)));
        incidents.forEach(i -> {
            lines.add("");
            if (escalated.contains(i.id())) {
                lines.add(ctx.t.get("warning.escalated"));
            }
            lines.add(ctx.v.incidentCard(i, null));
        });
        var keyboard = new Keyboard();
        if (more > 0) {
            lines.add("");
            lines.add(ctx.t.get("warning.more", more));
            keyboard.row(ctx.t.get("btn.favoriteIncidents"), "if:0");
        }
        out.text(ctx.target, String.join("\n", lines), keyboard
                .row(ctx.t.get("btn.favorites"), "favs:0", ctx.t.get("btn.disableWarnings"), "warnoff")
                .row(ctx.t.get("btn.home"), "menu"));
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
            case "alalb" -> {
                ctx.ackNow("");
                var alarm = users.alarms(ctx.user).stream().filter(x -> x.id() == Long.parseLong(a[1])).findFirst();
                if (alarm.isPresent()) {
                    ctx.s.albumBack = "alerts";
                    screens.cameras.album(ctx, screens.favorites.expand(ctx.user, alarm.get().favorites()),
                            "alalb:" + a[1]);
                } else {
                    alerts(ctx);
                }
            }
            case "alerts" -> alerts(ctx);
            case "an" -> {
                ctx.s.alarmFavorites = List.of();
                ctx.s.alarmDays = "";
                alarmFavorites(ctx);
            }
            case "at" -> toggleAlarmFavorite(ctx, Long.parseLong(a[1]),
                    a.length > 2 ? Integer.parseInt(a[2]) : 0);
            case "afp" -> alarmFavorites(ctx, Integer.parseInt(a[1]));
            case "ad" -> alarmDays(ctx);
            case "ady" -> {
                ctx.s.alarmDays = a[1];
                alarmTime(ctx);
            }
            case "adt" -> toggleAlarmDay(ctx, a[1]);
            case "atime" -> alarmTime(ctx);
            case "atm" -> {
                if (!createAlarm(ctx, a[1] + ":" + a[2])) {
                    alarmTime(ctx);
                }
            }
            case "adel" -> {
                users.removeAlarm(ctx.user, Long.parseLong(a[1]));
                ctx.toast = ctx.t.get("toast.alarmRemoved");
                alerts(ctx);
            }
            default -> {
                return false;
            }
        }
        return true;
    }
}
