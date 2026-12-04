/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import es.vistavial.domain.Camera;
import es.vistavial.domain.Direction;
import es.vistavial.domain.Region;
import es.vistavial.domain.RoadQuery;
import es.vistavial.ports.UserRepository.Preferences;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Modo inline ({@code @vistavialbot A-6 km 20} en cualquier chat): busca las cámaras de un PK para compartirlas.
 */
final class InlineSearch extends ScreenGroup {

    /** Límite de acciones por usuario y minuto, compartido con el chat. */
    private final Predicate<Long> throttled;

    /**
     * Crea la búsqueda inline.
     *
     * @param screens   servicios compartidos del bot
     * @param throttled cuenta una acción del usuario y devuelve {@code true} si supera su límite por minuto
     */
    InlineSearch(Screens screens, Predicate<Long> throttled) {
        super(screens);
        this.throttled = throttled;
    }

    /**
     * Modo inline ({@code @vistavialbot A-6 km 20} en cualquier chat): devuelve hasta 10 cámaras para compartir. Si el
     * usuario no aceptó el aviso de uso o debe confirmar el modo acompañante, se le invita a abrir el bot.
     *
     * @param q consulta inline ({@code inline_query}) recibida
     * @throws Exception si Telegram rechaza la respuesta o falla la red
     */
    void answer(JsonNode q) throws Exception {
        long user = q.at("/from/id").asLong();
        Preferences prefs = users.preferences(user);
        var t = Texts.of(prefs.language());
        var views = new Views(t, screens.clock.get(), prefs.plainText());
        var results = new ArrayList<Map<String, Object>>();
        var query = RoadQuery.parse(q.path("query").asText(""));
        long now = screens.clock.get().getEpochSecond();
        boolean consent = screens.motion.needsConsent(user, now);
        boolean allowed = prefs.accepted() && !consent && !throttled.test(user);
        if (allowed && query.isPresent()) {
            var rq = query.get();
            // Mismo criterio que en el chat: sentido pedido o, si no se indica, el preferido (y ambos si no hay).
            Direction d = rq.direction() != null ? rq.direction() : prefs.direction();
            var found = feeds.cameras().closestByPk(rq.road(), rq.pk(), d);
            if (found.isEmpty() && d != Direction.BOTH) {
                found = feeds.cameras().closestByPk(rq.road(), rq.pk(), Direction.BOTH);
            }
            for (Camera c : found.stream().limit(10).toList()) {
                var near = feeds.incidentsAround(c, CameraScreens.CAMERA_INCIDENT_RADIUS_KM);
                results.add(Map.of("type", "photo", "id", c.id(), "photo_url", c.imageUrl(),
                        "thumbnail_url", c.imageUrl(), "title", views.cameraButton(c),
                        "caption", views.caption(c, null, near, feeds.incidentsUpdated(Region.of(c.point()).orElse(null)),
                                screens.motion.isPassenger(user, now)),
                        "parse_mode", "HTML"));
            }
        }
        var answer = new LinkedHashMap<String, Object>();
        answer.put("inline_query_id", q.path("id").asText());
        answer.put("results", results);
        // Los resultados dependen de si el usuario se desplaza: con una ubicación en directo activa no se guardan.
        boolean live = screens.motion.isMoving(user, now) || screens.motion.isPassenger(user, now);
        answer.put("cache_time", live ? 0 : 30);
        answer.put("is_personal", true);
        if (!allowed || results.isEmpty()) {
            String hint = !prefs.accepted() ? "inline.start" : consent ? "inline.passenger" : "inline.hint";
            answer.put("button", Map.of("text", t.get(hint), "start_parameter", "inline"));
        }
        out.api().call("answerInlineQuery", answer);
    }
}
