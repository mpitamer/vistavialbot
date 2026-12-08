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
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Modo inline ({@code @vistavialbot A-6 km 20} en cualquier chat): busca las cámaras de un PK para compartirlas.
 */
final class InlineSearch extends ScreenGroup {

    /**
     * Intervalo con el que cambia la versión de las direcciones de las imágenes, en segundos: el ritmo al que las
     * cámaras de la DGT publican una foto nueva.
     */
    static final long IMAGE_VERSION_SECONDS = 120;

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
        var query = RoadQuery.parse(q.path("query").asText(""));
        long now = screens.clock.get().getEpochSecond();
        boolean consent = screens.motion.needsConsent(user, now);
        boolean allowed = prefs.accepted() && !consent && !throttled.test(user);
        List<Map<String, Object>> results = allowed && query.isPresent()
                ? results(user, prefs, views, query.get(), now) : List.of();
        var answer = new LinkedHashMap<String, Object>();
        answer.put("inline_query_id", q.path("id").asText());
        answer.put("results", results);
        // Los resultados dependen de si el usuario se desplaza: si se mueve o va de acompañante, Telegram no los guarda.
        boolean live = screens.motion.isMoving(user, now) || screens.motion.isPassenger(user, now);
        answer.put("cache_time", live ? 0 : 30);
        answer.put("is_personal", true);
        if (!allowed || results.isEmpty()) {
            String hint = !prefs.accepted() ? "inline.start" : consent ? "inline.passenger" : "inline.hint";
            answer.put("button", Map.of("text", t.get(hint), "start_parameter", "inline"));
        }
        out.api().call("answerInlineQuery", answer);
    }

    /**
     * Fotos de las cámaras más próximas al PK pedido, como resultados del modo inline: hasta 10, del sentido pedido o,
     * si no se indica, del preferido (y de ambos si no hay ninguna), igual que en el chat.
     *
     * @param user usuario que consulta
     * @param prefs sus preferencias
     * @param views formato de los pies de foto
     * @param rq carretera, PK y sentido pedidos
     * @param now instante actual, en segundos Unix
     * @return los resultados
     */
    private List<Map<String, Object>> results(long user, Preferences prefs, Views views, RoadQuery rq, long now) {
        Direction d = rq.direction() != null ? rq.direction() : prefs.direction();
        var found = feeds.cameras().closestByPk(rq.road(), rq.pk(), d);
        if (found.isEmpty() && d != Direction.BOTH) {
            found = feeds.cameras().closestByPk(rq.road(), rq.pk(), Direction.BOTH);
        }
        boolean passenger = screens.motion.isPassenger(user, now);
        var results = new ArrayList<Map<String, Object>>();
        for (Camera c : found.stream().limit(10).toList()) {
            var near = feeds.incidentsAround(c, CameraScreens.CAMERA_INCIDENT_RADIUS_KM);
            String url = versionedUrl(c.imageUrl(), now);
            Instant updated = feeds.incidentsUpdated(Region.of(c.point()).orElse(null));
            results.add(Map.of("type", "photo", "id", c.id(), "photo_url", url, "thumbnail_url", url,
                    "title", views.cameraButton(c), "caption", views.caption(c, null, near, updated, passenger),
                    "parse_mode", "HTML"));
        }
        return results;
    }

    /**
     * Dirección de la imagen con una versión que cambia cada {@link #IMAGE_VERSION_SECONDS}. En el modo inline es
     * Telegram quien descarga la imagen, y guarda su copia por dirección: como la de cada cámara es siempre la misma,
     * seguía sirviendo una foto de horas o días antes. Los servidores de las cámaras ignoran el parámetro y devuelven
     * la imagen actual, y Telegram la vuelve a pedir en cuanto cambia la versión.
     *
     * @param url dirección de la imagen de la cámara
     * @param now instante actual, en segundos Unix
     * @return la dirección con el parámetro {@code vv} de versión
     */
    static String versionedUrl(String url, long now) {
        return url + (url.contains("?") ? "&" : "?") + "vv=" + now / IMAGE_VERSION_SECONDS;
    }

    /**
     * El modo inline no tiene botones propios: sus resultados abren el chat con el bot, donde los atiende el grupo de
     * cada pantalla.
     *
     * @param ctx contexto de la acción
     * @param a acción partida por {@code :}
     * @return siempre {@code false}
     */
    @Override
    boolean action(Ctx ctx, String[] a) {
        return false;
    }
}
