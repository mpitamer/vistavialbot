/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import static es.vistavial.TestData.camera;
import static es.vistavial.TestData.incident;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import es.vistavial.adapters.persistence.SqliteUserRepository;
import es.vistavial.domain.Direction;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.IncidentType;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Recorre los flujos del bot de principio a fin contra un Telegram falso que valida cada llamada. */
class BotControllerTest {

    private static final long USER = 42;
    private static final long ADMIN = 1;
    /** Lunes 30/11/2026, 20:00 en Madrid. */
    private static final Instant NOW = Instant.parse("2026-11-30T19:00:00Z");

    @TempDir
    Path dir;

    private final AtomicReference<Instant> clock = new AtomicReference<>(NOW);
    private RecordingGateway api;
    private FakeTraffic traffic;
    private SqliteUserRepository users;
    private BotController bot;
    private AlertScheduler alerts;
    private int nextUpdate = 1;

    /** Prepara un bot completo con un Telegram simulado, cinco cámaras de la A-6 y dos incidencias. */
    @BeforeEach
    void setUp() throws Exception {
        api = new RecordingGateway();
        traffic = new FakeTraffic(
                List.of(camera("a", 10, Direction.UP), camera("b", 20, Direction.UP), camera("c", 30, Direction.UP),
                        camera("d", 20.2, Direction.DOWN), camera("e", 60, Direction.DOWN)),
                List.of(incident("i1", "A-6", 12, 14, IncidentType.ROADWORKS, new GeoPoint(40.55, -3.83)),
                        incident("i2", "M-30", 3, 3, IncidentType.ACCIDENT, new GeoPoint(40.41, -3.69))),
                NOW.minusSeconds(120));
        users = new SqliteUserRepository(dir.resolve("bot.db"), 25, 5, "es");
        bot = new BotController(new Messenger(api), traffic, users, traffic, Set.of(ADMIN), clock::get);
        alerts = new AlertScheduler(users, traffic, bot, clock::get, (user, task) -> task.run());
    }

    /** Detiene el bot y cierra la base de datos. */
    @AfterEach
    void tearDown() throws Exception {
        bot.close();
        alerts.close();
        users.close();
    }

    // ---------------------------------------------------------------- Ayudantes

    /** Mensaje de un chat privado del usuario, sin contenido. */
    private Map<String, Object> message(long user) {
        var m = new HashMap<String, Object>();
        m.put("message_id", 10);
        m.put("chat", Map.of("id", user, "type", "private"));
        m.put("from", Map.of("id", user, "language_code", "es"));
        m.put("date", clock.get().getEpochSecond());
        return m;
    }

    /** Entrega una actualización y comprueba que la pantalla resultante permite volver al menú. */
    private void update(String kind, Object payload) {
        int before = api.calls.size();
        bot.handle(TelegramClient.JSON.valueToTree(Map.of("update_id", nextUpdate++, kind, payload)));
        api.assertCanGoHome(before);
    }

    /** El usuario de prueba escribe {@code text}. */
    private void send(String text) {
        send(USER, text);
    }

    /** Un usuario escribe {@code text}. */
    private void send(long user, String text) {
        var m = message(user);
        m.put("text", text);
        update("message", m);
    }

    /** Pulsa un botón del último mensaje mostrado. */
    private void press(String action) {
        var m = message(USER);
        m.put("message_id", 77);
        String last = api.calls.stream().map(RecordingGateway.Call::method)
                .filter(x -> x.startsWith("send") || x.startsWith("edit")).reduce((a, b) -> b).orElse("");
        if (last.equals("sendPhoto") || last.equals("editMessageMedia") || last.equals("editMessageReplyMarkup")) {
            m.put("photo", List.of(Map.of("file_id", "x")));
        }
        update("callback_query", Map.of("id", "cb" + nextUpdate, "from", Map.of("id", USER),
                "data", Keyboard.VERSION + ":" + action, "message", m));
    }

    /** Pulsa el primer botón del último mensaje cuyo texto contiene {@code label}. */
    private void pressLabel(String label) {
        press(api.lastScreen().action(label));
    }

    /** El usuario envía una ubicación normal. */
    private void location(double lat, double lon) {
        var m = message(USER);
        m.put("location", Map.of("latitude", lat, "longitude", lon));
        update("message", m);
    }

    /**
     * El usuario comparte (o actualiza) una ubicación en directo.
     *
     * @param lat    latitud (la longitud es fija)
     * @param start  inicio de la ubicación en directo; identifica la sesión
     * @param at     instante de la muestra
     * @param edited {@code true} para una actualización de la misma ubicación en directo
     */
    private void liveLocation(double lat, long start, long at, boolean edited) {
        var m = message(USER);
        m.put("message_id", 500 + (int) (start % 1000)); // Un mensaje por cada ubicación en directo
        m.put("date", start);
        if (edited) {
            m.put("edit_date", at);
        }
        m.put("location", Map.of("latitude", lat, "longitude", -3.70, "live_period", 3600));
        update(edited ? "edited_message" : "message", m);
    }

    /** El usuario empieza y acepta el aviso de uso. */
    private void accept() {
        send("/start");
        pressLabel("Entendido");
        api.clear();
    }

    /** Texto de la última pantalla mostrada. */
    private String screen() {
        return api.lastScreen().text();
    }

    // ---------------------------------------------------------------- Pruebas

    /** Hasta aceptar el aviso de uso responsable solo se muestra la bienvenida. */
    @Test
    void welcomeRequiresAcceptingTheSafetyNotice() throws Exception {
        bot.register();
        assertTrue(api.count("setMyCommands") >= 2, "Comandos en español e inglés");
        send("A-6 km 20");
        assertTrue(screen().contains("Uso responsable"));
        assertEquals(0, api.count("sendPhoto"));
        pressLabel("Entendido");
        assertEquals("editMessageText", api.lastScreen().method());
        assertTrue(screen().contains("¿Qué quieres consultar?"));
        assertTrue(screen().contains("5 cámaras"));
        assertTrue(users.preferences(USER).accepted());
    }

    /**
     * Una cámara a mitad de un corte largo lo muestra en su ficha, aunque el inicio del corte esté a más de 5 km; y
     * una incidencia de su misma carretera cuyo tramo de PK la incluye, aunque no se publique su posición final.
     */
    @Test
    void camerasShowIncidentsWhoseSectionCoversThem() {
        accept();
        // Corte de la A-6 entre los PK 0 y 50: empieza junto a la cámara «a» (PK 10) y termina pasado la «e» (PK 60).
        var start = camera("x", 0, Direction.UP).point();
        var end = camera("y", 50, Direction.UP).point();
        traffic.incidents = List.of(new es.vistavial.domain.Incident("cut", "A-6", 0, 50, Direction.UP, start, "",
                "MADRID", IncidentType.CLOSURE, List.of("roadClosed"), es.vistavial.domain.Severity.HIGHEST, null,
                null, "", "DGT", end));
        press("cam:c"); // PK 30: a unos 28 km del inicio del corte.
        assertTrue(screen().contains("Corte de tráfico"), "El corte llega hasta la cámara");

        traffic.incidents = List.of(incident("pk", "A-6", 25, 35, IncidentType.ROADWORKS, start));
        press("cam:c");
        assertTrue(screen().contains("Obras"), "Mismo tramo de PK aunque su posición sea la del inicio");
    }

    /** Busca por texto y navega entre cámaras: PK anterior y siguiente, sentido contrario, mapa y «Actualizar». */
    @Test
    void searchesByTextAndNavigatesBetweenCameras() {
        accept();
        send("A-6 km 20");
        assertTrue(screen().contains("varias cámaras"), "PK 20 tiene cámara en ambos sentidos");
        pressLabel("PK 20 ⬆️");
        var photo = api.lastScreen();
        assertEquals("sendPhoto", photo.method());
        assertArrayEquals("b".getBytes(), photo.uploads().get("p0"));
        assertTrue(photo.text().contains("A-6 · PK 20"));
        assertTrue(photo.text().contains("Creciente") && !photo.text().contains("hacia"), "Sentido sin destino lejano");
        assertTrue(photo.text().contains("Obras"), "Incidencia a menos de 5 km");
        assertEquals(1, api.count("deleteMessage"), "El menú de texto se sustituye por la foto");

        assertTrue(photo.buttons().stream().anyMatch(b -> b.startsWith("⏪ PK 10 ")), "Muestra el PK anterior");
        assertTrue(photo.buttons().stream().anyMatch(b -> b.startsWith("PK 30 ⏩")), "Muestra el PK siguiente");

        assertTrue(traffic.refreshed.isEmpty(), "Abrir una cámara no fuerza la comprobación");
        pressLabel("Actualizar");
        assertEquals(List.of("b"), traffic.refreshed, "«Actualizar» pregunta al servidor por una imagen más reciente");
        pressLabel("PK 30 ⏩");
        assertEquals("editMessageMedia", api.lastScreen().method());
        assertArrayEquals("c".getBytes(), api.lastScreen().uploads().get("p0"));
        assertTrue(api.lastScreen().buttons().stream().noneMatch(b -> b.contains("⏩")), "Última cámara: sin «siguiente»");
        pressLabel("⏪ PK 20");
        pressLabel("⏪ PK 10");
        assertArrayEquals("a".getBytes(), api.lastScreen().uploads().get("p0"));
        press("pv:a");
        assertTrue(api.toasts().getLast().contains("No hay más cámaras"));
        press("nx:a");
        pressLabel("Otro sentido");
        assertArrayEquals("d".getBytes(), api.lastScreen().uploads().get("p0"));
        pressLabel("Mapa");
        assertEquals(1, api.count("sendVenue"));
        pressLabel("Volver a la cámara");
        assertArrayEquals("d".getBytes(), api.lastScreen().uploads().get("p0"));
    }

    /** Recorre tipos de vía, carreteras, tramos y sentidos, y envía un álbum con su mensaje de navegación. */
    @Test
    void browsesRoadsRangesAndAlbums() {
        accept();
        send("/camaras");
        pressLabel("Autopistas");
        pressLabel("A-6 (5)");
        assertTrue(screen().contains("escribe un punto kilométrico"));
        pressLabel("PK 0–50");
        assertFalse(screen().contains("A Coruña"), "Sin lista de destinos");
        pressLabel("Creciente (3)");
        assertTrue(screen().contains("3 cámaras"));
        pressLabel("Ver en álbum");
        var album = api.calls.stream().filter(c -> c.method().equals("sendMediaGroup")).reduce((a, b) -> b)
                .orElseThrow();
        assertEquals(3, album.uploads().size());
        assertTrue(screen().contains("3 imágenes enviadas"), "Tras el álbum, un mensaje con botones");
        pressLabel("Atrás");
        assertTrue(screen().contains("3 cámaras"), "«Atrás» vuelve a la lista");

        send("/camaras");
        pressLabel("Autopistas");
        pressLabel("A-6 (5)");
        send("59");
        assertArrayEquals("e".getBytes(), api.lastScreen().uploads().get("p0"), "PK escrito tras elegir carretera");
        send("A-6");
        assertTrue(screen().contains("Elige un tramo"), "Solo la carretera muestra sus tramos");
        send("B-23 km 4");
        assertTrue(screen().contains("No encuentro cámaras"));
        send("qué tal");
        assertTrue(screen().contains("No he entendido"));
    }

    /**
     * Desde «Cerca de mí» se marcan cámaras y se guardan en un grupo; los favoritos muestran el grupo plegado, que abre
     * todas sus cámaras en un álbum. Un favorito se puede mover de grupo, los grupos se renombran (uniéndose si el
     * nombre ya existe) y deshacer un grupo conserva sus favoritos.
     */
    @Test
    void savesNearbyCamerasInGroups() {
        accept();
        send("/cerca");
        location(40.42, -3.70);
        pressLabel("Guardar en un grupo");
        assertTrue(screen().contains("paso 1 de 2"));
        pressLabel("PK 10");
        pressLabel("PK 20 ⬆️");
        pressLabel("Continuar");
        assertTrue(screen().contains("paso 2 de 2") && screen().contains("2 cámaras"));
        pressLabel("Trabajo");
        assertTrue(api.toasts().getLast().contains("2 guardadas en «Trabajo»"));
        assertTrue(screen().contains("<b>Trabajo</b> · 2 cámaras"), "Pantalla del grupo");

        pressLabel("Ver todas en álbum");
        assertEquals(2, ((List<?>) api.calls.stream().filter(c -> c.method().equals("sendMediaGroup"))
                .reduce((a, b) -> b).orElseThrow().fields().get("media")).size(), "Las dos cámaras del grupo");

        send("/favoritos");
        assertTrue(api.lastScreen().buttons().stream().anyMatch(b -> b.startsWith("📁 Trabajo · 2")), "Grupo plegado");
        assertTrue(api.lastScreen().buttons().stream().noneMatch(b -> b.contains(" => 2:fo:")),
                "Sus favoritos no se repiten fuera del grupo");

        pressLabel("Trabajo");
        pressLabel("✏️");
        assertTrue(screen().contains("Grupo: Trabajo"));
        pressLabel("Cambiar grupo");
        assertTrue(api.lastScreen().buttons().stream().anyMatch(b -> b.contains("Sin grupo")));
        pressLabel("Otro nombre");
        send("Gimnasio");
        assertTrue(screen().contains("<b>Gimnasio</b> · 1 cámara"));

        pressLabel("Renombrar");
        send("trabajo"); // Ya existe (sin distinguir mayúsculas): se unen.
        assertTrue(screen().contains("<b>Trabajo</b> · 2 cámaras"), "Grupos unidos");
        assertEquals(1, users.groups(USER).size());

        pressLabel("Deshacer grupo");
        assertTrue(users.groups(USER).isEmpty());
        assertEquals(2, users.favorites(USER).size(), "Deshacer el grupo conserva los favoritos");
    }

    /** Guarda, renombra y elimina favoritos (con confirmación). */
    @Test
    void savesRenamesAndRemovesFavorites() throws Exception {
        accept();
        press("cam:b");
        pressLabel("Guardar");
        assertTrue(api.toasts().getLast().contains("guardada"));
        assertEquals("editMessageReplyMarkup", api.calls.get(api.calls.size() - 2).method());
        press("segfav:A6:0");
        send("/favoritos");
        assertTrue(screen().contains("Tus favoritos</b> (2)"));
        pressLabel("✏️");
        assertTrue(screen().contains("Grupo: sin grupo"), "Ficha del favorito");
        pressLabel("Renombrar");
        send("Salida de casa");
        assertTrue(screen().contains("<b>Salida de casa</b>"), "Vuelve a la ficha con el nombre nuevo");
        send("/favoritos");
        pressLabel("Salida de casa");
        assertArrayEquals("b".getBytes(), api.lastScreen().uploads().get("p0"));
        send("/favoritos");
        pressLabel("A-6 · PK 0–50");
        assertTrue(screen().contains("4 cámaras"));
        send("/favoritos");
        pressLabel("🗑");
        assertTrue(screen().contains("¿Eliminar"));
        pressLabel("Sí, eliminar");
        assertEquals(1, users.favorites(USER).size());
    }

    /** Crea una alerta en tres pasos y la entrega una sola vez, solo los días elegidos. */
    @Test
    void schedulesAndDeliversTripAlertsOnce() {
        accept();
        press("cam:b");
        pressLabel("Guardar");
        send("/alertas");
        pressLabel("Nueva alerta");
        pressLabel("PK 20");
        pressLabel("Continuar");
        pressLabel("lunes a viernes");
        assertTrue(screen().contains("paso 3 de 3"));
        send("7:40");
        assertEquals(1, users.alarms(USER).size());
        assertTrue(screen().contains("07:40"));
        api.clear();

        var monday = ZonedDateTime.parse("2026-11-30T07:40:00+01:00[Europe/Madrid]");
        clock.set(monday.toInstant());
        traffic.updated = monday.toInstant();
        alerts.tick(monday.minusMinutes(1));
        assertEquals(0, api.count("sendPhoto"));
        alerts.tick(monday);
        alerts.tick(monday.plusSeconds(20));
        assertEquals(1, api.count("sendPhoto"), "Una sola entrega por día");
        assertTrue(api.calls.stream().anyMatch(c -> c.text().contains("Mi trayecto · 07:40")));
        api.clear();
        alerts.tick(monday.plusDays(5)); // sábado
        assertEquals(0, api.calls.size());
    }

    /** Recupera una alerta de un minuto que no se revisó, sin disparar las que ya habían pasado. */
    @Test
    void recoversAlertsFromSkippedMinutesWithoutFiringPastOnes() {
        accept();
        press("cam:b");
        pressLabel("Guardar");
        var monday = ZonedDateTime.parse("2026-11-30T07:38:00+01:00[Europe/Madrid]");
        clock.set(monday.toInstant());
        traffic.updated = monday.toInstant();
        alerts.tick(monday);
        users.addAlarm(USER, "07:40", "12345", users.favorites(USER).stream().map(f -> f.id()).toList());
        users.addAlarm(USER, "07:30", "12345", users.favorites(USER).stream().map(f -> f.id()).toList());
        api.clear();
        alerts.tick(monday.plusMinutes(5)); // El equipo estuvo ocupado: no hubo revisión a las 07:40.
        assertEquals(1, api.count("sendPhoto"), "Se recupera la alerta de las 07:40, no la de las 07:30");
        assertTrue(api.calls.stream().anyMatch(c -> c.text().contains("Mi trayecto · 07:40")));
    }

    /** Las sesiones inactivas se liberan sin romper la navegación. */
    @Test
    void releasesIdleSessions() {
        accept();
        send("/cerca");
        location(40.42, -3.70);
        clock.set(NOW.plus(BotController.SESSION_IDLE).plusSeconds(60));
        bot.housekeeping();
        press("near");
        assertTrue(screen().contains("Cerca de mí"), "Sin sesión, vuelve a pedir la ubicación");
    }

    /** Muestra lo que hay cerca de una ubicación, con incidencias y paneles. */
    @Test
    void showsWhatIsNearALocation() {
        accept();
        send("/cerca");
        assertTrue(api.last().fields().get("reply_markup").toString().contains("request_location"));
        location(40.43, -3.71);
        String text = screen();
        assertTrue(text.contains("Cerca de ti"));
        assertTrue(text.contains("Incidencias graves"), "Accidente en la M-30 dentro del radio");
        assertTrue(text.contains("1 accidente") && text.contains("1 obra"));
        pressLabel("Paneles");
        assertTrue(screen().contains("Retenciones km 18 &lt;precaucion&gt;"), "Texto de panel legible y escapado");
        press("near");
        pressLabel("Incidencias (2)");
        assertTrue(screen().contains("Accidente"));
        assertTrue(screen().contains("Las Rozas de Madrid (Madrid)"));
    }

    /**
     * En movimiento se pide confirmar el modo acompañante; tras confirmarlo se envía lo pedido y no se vuelve a
     * preguntar en la misma ubicación en directo.
     */
    @Test
    void asksForPassengerConsentWhileMoving() {
        accept();
        long t = NOW.getEpochSecond() - 20;
        liveLocation(40.4168, t, t, false);
        liveLocation(40.4200, t, t + 10, true); // ~355 m en 10 s
        api.clear();
        send("A-6 km 10");
        assertTrue(screen().contains("en movimiento"));
        assertEquals(0, api.count("sendPhoto"), "Sin consentimiento no se envían imágenes");
        update("inline_query", Map.of("id", "q1", "from", Map.of("id", USER), "query", "A-6 km 20"));
        assertEquals(List.of(), api.last().fields().get("results"));
        assertTrue(api.last().fields().get("button").toString().contains("acompañante"));

        pressLabel("Acompañante, no conduzco");
        assertTrue(api.toasts().getLast().contains("Modo acompañante"));
        var photo = api.lastScreen();
        assertArrayEquals("a".getBytes(), photo.uploads().get("p0"), "Se envía la cámara que había pedido");
        assertTrue(photo.text().contains("Modo acompañante"));
        press("album");
        assertEquals(1, api.count("sendMediaGroup"), "El consentimiento sigue vigente");
        update("inline_query", Map.of("id", "q2", "from", Map.of("id", USER), "query", "A-6 km 20"));
        assertFalse(((List<?>) api.last().fields().get("results")).isEmpty());

        liveLocation(40.4168, t + 15, t + 15, false); // Nueva ubicación en directo: se vuelve a preguntar
        liveLocation(40.4200, t + 15, t + 25, true);
        press("cam:b");
        assertTrue(screen().contains("en movimiento"));
    }

    /** El modo inline devuelve cámaras para compartir. */
    @Test
    void sharesCamerasInline() {
        accept();
        update("inline_query", Map.of("id", "q1", "from", Map.of("id", USER), "query", "A-6 km 30"));
        var results = (List<?>) api.last().fields().get("results");
        assertEquals(1, results.size());
        assertTrue(results.getFirst().toString().contains("https://example.test/c.jpg"));
        users.update(USER, es.vistavial.ports.UserRepository.Setting.DIRECTION, Direction.DOWN);
        update("inline_query", Map.of("id", "q3", "from", Map.of("id", USER), "query", "A-6 km 20"));
        assertTrue(api.last().fields().get("results").toString().contains("https://example.test/d.jpg"),
                "Sin sentido en la consulta se usa el preferido, como en el chat");
        update("inline_query", Map.of("id", "q2", "from", Map.of("id", 999), "query", "A-6 km 30"));
        assertTrue(api.last().fields().containsKey("button"), "Usuario sin aceptar: botón para abrir el bot");
    }

    /** Lista incidencias por provincia, por carretera, por búsqueda y de vialidad invernal. */
    @Test
    void listsIncidentsByProvinceRoadAndWinter() {
        accept();
        send("/incidencias");
        assertTrue(screen().contains("<b>2</b> incidencias activas"));
        pressLabel("Por provincia");
        pressLabel("Madrid (2)");
        assertTrue(screen().contains("Incidencias en Madrid"));
        assertTrue(screen().indexOf("Accidente") < screen().indexOf("Obras"), "Primero las más graves");
        send("/incidencias");
        pressLabel("Por carretera");
        pressLabel("A-6 (1)");
        assertTrue(screen().contains("PK 12–14"));
        pressLabel("Cámaras de esta carretera");
        assertTrue(screen().contains("Elige un tramo"));
        send("/puertos");
        assertTrue(screen().contains("no hay incidencias por nieve"));
        send("/incidencias");
        pressLabel("Buscar");
        send("m30");
        assertTrue(screen().contains("Incidencias en la M-30"));
    }

    /** Avisa de las incidencias graves nuevas en los favoritos, no de las que ya existían. */
    @Test
    void notifiesNewSevereIncidentsOnFavorites() {
        accept();
        press("segfav:A6:0");
        send("/ajustes");
        pressLabel("Avisos de cortes: no");
        assertTrue(users.preferences(USER).warnings());
        api.clear();
        alerts.tick(NOW.atZone(Texts.MADRID));
        assertEquals(0, api.count("sendMessage"), "Las incidencias previas no se notifican");
        var p = new GeoPoint(40.5, -3.8);
        var updated = new ArrayList<>(traffic.incidents);
        updated.add(incident("i3", "A-6", 25, 26, IncidentType.CLOSURE, p));
        traffic.incidents = updated;
        traffic.updated = NOW.minusSeconds(30); // Llega un parte nuevo.
        alerts.tick(NOW.atZone(Texts.MADRID));
        alerts.tick(NOW.atZone(Texts.MADRID).plusSeconds(15));
        assertEquals(1, api.count("sendMessage"));
        assertTrue(screen().contains("Aviso en tus favoritos"));
        assertTrue(screen().contains("Corte de tráfico"));
    }

    /** Se puede abandonar la ruta y la petición de ubicación en cualquier paso con «Atrás». */
    @Test
    void canLeaveTheRouteAndLocationRequestsAtAnyStep() {
        accept();
        send("/ruta");
        assertTrue(String.valueOf(api.lastScreen().fields().get("reply_markup")).contains("‹ Atrás"),
                "La petición del origen tiene «Atrás»");
        send("‹ Atrás");
        assertTrue(screen().contains("¿Qué quieres consultar?"), "Atrás desde el origen vuelve al menú");
        send("40,42 -3,70"); // Ya no hay ninguna ruta en curso: se interpreta como texto normal.
        assertFalse(screen().contains("Ruta aproximada"));

        send("/ruta");
        location(40.42, -3.70);
        assertTrue(screen().contains("destino"));
        pressLabel("Atrás");
        assertTrue(screen().contains("origen"), "Atrás desde el destino vuelve a pedir el origen");

        send("/incidencias");
        pressLabel("Cerca de mí");
        send("Atrás"); // También sin emoji (lectura simplificada o escrito a mano).
        assertTrue(screen().contains("Incidencias de tráfico"), "Vuelve a la pantalla desde la que se pidió");
    }

    /** Calcula una ruta a partir de dos ubicaciones o de coordenadas escritas. */
    @Test
    void plansAnApproximateRoute() {
        accept();
        send("/ruta");
        location(40.42, -3.70);
        assertTrue(screen().contains("destino"));
        location(40.75, -4.05);
        assertTrue(screen().contains("Ruta aproximada"));
        assertTrue(screen().contains("4 cámaras"));
        send("/ruta");
        send("40.42,-3.70 / 40.49,-3.77");
        assertTrue(screen().contains("Ruta aproximada"));
    }

    /** Aplica la lectura sin emojis, el idioma y los ajustes con sus pantallas de opciones. */
    @Test
    void appliesAccessibilityAndLanguageSettings() {
        accept();
        send("/ajustes");
        pressLabel("Lectura sin emojis: no");
        assertTrue(users.preferences(USER).plainText());
        send("/menu");
        String plain = screen();
        assertFalse(plain.contains("🚦") || plain.contains("📷"), "Sin emojis: " + plain);
        assertTrue(plain.contains("Vista Vial"));
        assertTrue(api.lastScreen().buttons().stream().noneMatch(b -> b.contains("📷")));
        assertEquals("Cámaras", Messenger.stripEmoji("📷 Cámaras"));

        send("/ajustes");
        pressLabel("English");
        send("/menu");
        assertTrue(screen().contains("What would you like to check?"));
        pressLabel("Settings");
        pressLabel("Search radius: 25 km");
        assertTrue(screen().contains("Distance around your location"), "Explica el ajuste");
        // La lectura sin emojis sigue activa: la opción actual se marca con «✓», que no se elimina.
        assertTrue(api.lastScreen().buttons().stream().anyMatch(b -> b.startsWith("✓ 25 km")), "Marca el actual");
        pressLabel("50 km");
        assertEquals(50, users.preferences(USER).radiusKm());
        assertTrue(screen().contains("Settings"), "Vuelve a los ajustes");
        pressLabel("Preferred direction");
        pressLabel("Decreasing");
        assertEquals(Direction.DOWN, users.preferences(USER).direction());
        assertTrue(api.lastScreen().buttons().stream().noneMatch(b -> b.endsWith(":noop")),
                "Ningún botón de ajustes es solo un título");
    }

    /** Más de 10 cámaras se envían en álbumes de 10 con «Siguientes»; más de 10 favoritos, en páginas al crear una alerta. */
    @Test
    void pagesLongAlbumsAndFavoriteLists() {
        accept();
        var many = new ArrayList<es.vistavial.domain.Camera>();
        for (int i = 0; i < 12; i++) {
            many.add(camera("m" + i, 100 + i, Direction.UP));
        }
        traffic.catalog = new es.vistavial.application.CameraCatalog(many);
        many.forEach(c -> users.addFavorite(USER, "Cámara " + c.id(), c.id(), "A6", c.pk(), c.pk()));

        press("fall");
        assertEquals(10, ((List<?>) api.calls.stream().filter(c -> c.method().equals("sendMediaGroup")).findFirst()
                .orElseThrow().fields().get("media")).size(), "Primer álbum de 10");
        assertTrue(screen().contains("1–10 de 12"));
        pressLabel("Siguientes 2");
        assertEquals(2, ((List<?>) api.calls.stream().filter(c -> c.method().equals("sendMediaGroup"))
                .reduce((a, b) -> b).orElseThrow().fields().get("media")).size(), "Las 2 restantes");
        assertTrue(api.lastScreen().buttons().stream().noneMatch(b -> b.contains("Siguientes")), "No quedan más");

        send("/alertas");
        pressLabel("Nueva alerta");
        assertEquals(10, api.lastScreen().buttons().stream().filter(b -> b.contains(" => 2:at:")).count());
        pressLabel("Siguiente ›");
        pressLabel("Cámara m11");
        assertTrue(api.lastScreen().buttons().stream().anyMatch(b -> b.startsWith("✅ Cámara m11")),
                "El favorito 12 se puede elegir y la página se conserva al marcarlo");
    }

    /** Si el servidor de la cámara falla, el pie de foto dice que es la última imagen disponible. */
    @Test
    void marksFallbackImages() {
        accept();
        traffic.fallback.add("b");
        press("cam:b");
        assertTrue(screen().contains("No se pudo actualizar"));
    }

    /** El registro de un error describe su tipo y su ubicación, nunca su mensaje (que puede contener texto del usuario). */
    @Test
    void describesErrorsWithoutUserText() {
        var error = new IllegalStateException("envuelta", new NumberFormatException("For input string: \"secreto\""));
        String described = BotController.describe(error);
        assertTrue(described.contains("IllegalStateException") && described.contains("NumberFormatException"));
        assertFalse(described.contains("secreto") || described.contains("envuelta"));
    }

    /** «Desactivar avisos» siempre los desactiva: pulsarlo otra vez (o en un mensaje antiguo) no los reactiva. */
    @Test
    void disablingWarningsIsIdempotent() {
        accept();
        users.update(USER, es.vistavial.ports.UserRepository.Setting.WARNINGS, true);
        press("warnoff");
        assertFalse(users.preferences(USER).warnings());
        press("warnoff");
        assertFalse(users.preferences(USER).warnings(), "Sigue desactivado");
        press("warn"); // Botón de una versión anterior: muestra el ajuste sin cambiarlo.
        assertFalse(users.preferences(USER).warnings());
        assertTrue(screen().contains("Ajustes"));
    }

    /**
     * Los botones de una lista anterior (álbum, guardar en un grupo) se reconocen como caducados en lugar de actuar
     * sobre otra lista; y las acciones lentas confirman la pulsación antes de descargar las imágenes.
     */
    @Test
    void rejectsButtonsFromOlderListsAndAnswersSlowActionsFirst() {
        accept();
        send("/cerca");
        location(40.42, -3.70);
        String oldAlbum = api.lastScreen().action("Ver en álbum");
        String oldGroup = api.lastScreen().action("Guardar en un grupo");
        press("cam:a");
        pressLabel("Atrás");
        pressLabel("Creciente");
        api.clear();
        press(oldAlbum);
        assertEquals(0, api.count("sendMediaGroup"), "El álbum anterior no envía la lista actual");
        assertTrue(api.toasts().getLast().contains("ya no está disponible"));
        location(41.0, -3.70); // Nueva búsqueda: la anterior caduca.
        press(oldGroup);
        assertTrue(api.toasts().getLast().contains("ya no está disponible"));

        api.clear();
        press("fall");
        int ack = api.calls.indexOf(api.calls.stream().filter(c -> c.method().equals("answerCallbackQuery"))
                .findFirst().orElseThrow());
        int photos = api.calls.indexOf(api.calls.stream().filter(c -> c.method().startsWith("sendMedia")
                || c.method().equals("sendPhoto") || c.method().equals("sendMessage")).findFirst().orElseThrow());
        assertTrue(ack < photos, "La pulsación se confirma antes de enviar el álbum");
    }

    /** Con muchos grupos, Favoritos y el selector de grupo se paginan en lugar de crecer sin límite. */
    @Test
    void pagesManyGroups() {
        accept();
        for (int i = 0; i < 12; i++) {
            long g = users.addGroup(USER, "Grupo " + i);
            users.setFavoriteGroup(USER, users.addFavorite(USER, "F" + i, "c" + i, "A6", i, i), g);
        }
        send("/favoritos");
        assertEquals(8, api.lastScreen().buttons().stream().filter(b -> b.contains(" => 2:fg:")).count());
        assertTrue(api.lastScreen().buttons().stream().anyMatch(b -> b.contains("Siguiente")));
        press("fgm:" + users.favorites(USER).getFirst().id());
        assertEquals(8, api.lastScreen().buttons().stream().filter(b -> b.contains(" => 2:gpk:")).count());
        pressLabel("Siguiente ›");
        assertEquals(3, api.lastScreen().buttons().stream().filter(b -> b.contains(" => 2:gpk:")).count(),
                "Los 11 grupos restantes (sin el actual) en dos páginas");
    }

    /** Gestiona imágenes no disponibles, botones de versiones anteriores y el límite de consultas. */
    @Test
    void handlesUnavailableImagesOldButtonsAndRateLimits() {
        accept();
        traffic.broken.add("b");
        press("cam:b");
        assertTrue(screen().contains("no está disponible"));
        assertTrue(api.lastScreen().buttons().stream().anyMatch(b -> b.contains("Reintentar")));

        var m = message(USER);
        update("callback_query", Map.of("id", "old", "from", Map.of("id", USER), "data", "1:menu", "message", m));
        assertTrue(api.toasts().getLast().contains("ya no está disponible"));

        api.clear();
        for (int i = 0; i < BotController.MAX_ACTIONS_PER_MINUTE + 5; i++) {
            send("/ayuda");
        }
        assertEquals(1, api.calls.stream().filter(c -> c.text().contains("muchas consultas")).count());
    }

    /** Solo los administradores ven las estadísticas. */
    @Test
    void reservesStatisticsForAdministrators() {
        accept();
        send("/stats");
        assertFalse(screen().contains("Estadísticas"));
        send(ADMIN, "/start");
        users.update(ADMIN, es.vistavial.ports.UserRepository.Setting.ACCEPTED, true);
        send(ADMIN, "/stats");
        assertTrue(screen().contains("Estadísticas"));
        assertTrue(screen().contains("incidents"));
    }
}
