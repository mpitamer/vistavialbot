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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import es.vistavial.adapters.persistence.SqliteUserRepository;
import es.vistavial.application.CameraCatalog;
import es.vistavial.domain.Camera;
import es.vistavial.domain.Direction;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.domain.IncidentType;
import es.vistavial.domain.Severity;
import es.vistavial.ports.MessageGateway;
import java.nio.file.Path;
import java.time.Duration;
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

    /**
     * Comprueba que todos los textos aparecen y en ese orden; un simple {@code indexOf(a) < indexOf(b)} daría
     * por buena una lista en la que falta {@code a}.
     */
    private static void assertInOrder(String text, String... parts) {
        int from = 0;
        for (String part : parts) {
            int at = text.indexOf(part, from);
            assertTrue(at >= 0, "Falta «" + part + "» (o no va en su orden) en: " + text);
            from = at + part.length();
        }
    }

    /** Como {@link #assertInOrder(String, String...)}, sobre una lista de métodos de la Bot API. */
    private static void assertInOrder(List<String> methods, String... names) {
        int from = 0;
        for (String name : names) {
            int at = methods.subList(from, methods.size()).indexOf(name);
            assertTrue(at >= 0, "Falta " + name + " (o no va en su orden) en: " + methods);
            from += at + 1;
        }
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
     * Una cámara a mitad de un corte largo lo muestra en su ficha, aunque el inicio del corte esté a más de 5
     * km; y una incidencia de su misma carretera cuyo tramo de PK la incluye, aunque no se publique su
     * posición final.
     */
    @Test
    void camerasShowIncidentsWhoseSectionCoversThem() {
        accept();
        // Corte de la A-6 entre los PK 0 y 50: empieza junto a la cámara «a» (PK 10) y termina pasado la «e»
        // (PK 60).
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

        send("/camaras A-6");
        assertTrue(screen().contains("Elige un tramo"), "El comando con carretera va directo a ella");
        send("/camaras a6 km 59");
        assertArrayEquals("e".getBytes(), api.lastScreen().uploads().get("p0"), "Y con PK, a la cámara");
        send("/camaras@vistavialbot  A-6 ");
        assertTrue(screen().contains("Elige un tramo"), "También con el nombre del bot y espacios de más");
    }

    /**
     * Desde «Cerca de mí» se marcan cámaras y se guardan en un grupo; los favoritos muestran el grupo
     * plegado, que abre todas sus cámaras en un álbum.
     * Un favorito se puede mover de grupo, los grupos se renombran (uniéndose si el nombre ya existe) y
     * deshacer un grupo conserva sus favoritos.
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

        // «Deshacer grupo» de un mensaje antiguo conserva su comportamiento: los favoritos se quedan, sin
        // grupo.
        long id = users.groups(USER).getFirst().id();
        press("fgd:" + id);
        assertTrue(users.groups(USER).isEmpty());
        assertEquals(2, users.favorites(USER).size(), "Deshacer el grupo conserva los favoritos");

        // Empezar a mover un favorito y marcar después una cámara de la lista: se guarda la cámara marcada, y
        // el favorito que se iba a mover no cambia de grupo.
        long second = users.favorites(USER).stream().filter(f -> f.label().contains("PK 20")).findFirst()
                .orElseThrow().id();
        location(40.42, -3.70);
        pressLabel("Guardar en un grupo");
        String markFirst = api.lastScreen().action("PK 10");
        press("fgm:" + second);
        press(markFirst);
        pressLabel("Continuar");
        assertTrue(screen().contains("1 cámara") && !screen().contains("PK 20"), "Se guarda la cámara marcada");
        pressLabel("Casa");
        assertEquals(0, users.favorite(USER, second).orElseThrow().group(), "El favorito no se ha movido");
    }

    /**
     * Al guardar en un grupo, el aviso dice cuántas cámaras, cuántas se movieron de otro grupo y cuántas ya
     * no existían; un botón de una lista de cercanas anterior muestra la actual, y «Atrás» al escribir el
     * nombre de un grupo vuelve a donde se estaba.
     */
    @Test
    void groupScreensReportWhatWasSavedAndGoBackWhereTheyCameFrom() {
        accept();
        press("ng:5"); // Lista de cercanas de otra sesión, sin ubicación todavía.
        assertEquals("Esa lista ya no está disponible: te muestro la actual", api.toasts().getLast());
        assertTrue(screen().contains("Cerca de mí"), "Pide la ubicación: " + screen());
        press("gpt"); // «Otro nombre» de un mensaje anterior, sin nada que guardar.
        assertEquals("favs:0", api.lastScreen().action("Atrás"));

        send("/cerca");
        location(40.42, -3.70);
        String stale = api.lastScreen().action("Guardar en un grupo");
        location(40.42, -3.70); // Lista nueva: el botón anterior caduca.
        api.clear();
        press(stale);
        assertTrue(api.toasts().getLast().startsWith("Esa lista ya no está disponible"));
        assertTrue(screen().contains("Cámaras más cercanas")
                && api.lastScreen().buttons().stream().anyMatch(b -> b.contains("PK 10")), "Muestra las cercanas actuales");

        pressLabel("Guardar en un grupo");
        pressLabel("PK 10");
        pressLabel("Continuar");
        pressLabel("Otro nombre");
        assertEquals("ngc", api.lastScreen().action("Atrás"), "Vuelve a elegir el grupo");
        pressLabel("Atrás");
        pressLabel("Casa");
        assertEquals("⭐ Guardado en «Casa»", api.toasts().getLast(), "Una sola cámara, en singular");

        location(40.42, -3.70);
        pressLabel("Guardar en un grupo");
        pressLabel("PK 10");
        pressLabel("PK 20 ⬆️");
        pressLabel("Continuar");
        traffic.catalog = new CameraCatalog(List.of(camera("a", 10, Direction.UP), camera("c", 30, Direction.UP),
                camera("d", 20.2, Direction.DOWN), camera("e", 60, Direction.DOWN))); // Desaparece la del PK 20.
        pressLabel("Trabajo");
        assertEquals("⭐ Guardado en «Trabajo» · 1 movidas de otro grupo · 1 ya no disponibles",
                api.toasts().getLast());

        long work = users.groups(USER).stream().filter(g -> g.name().equals("Trabajo")).findFirst().orElseThrow()
                .id();
        pressLabel("Renombrar");
        assertEquals("fg:" + work, api.lastScreen().action("Atrás"), "Renombrar vuelve al grupo");
        long favorite = users.favorites(USER).getFirst().id();
        press("fgm:" + favorite);
        pressLabel("Otro nombre");
        assertEquals("fgm:" + favorite, api.lastScreen().action("Atrás"), "Mover un favorito vuelve a elegir grupo");
    }

    /**
     * Una búsqueda por PK avisa solo si la cámara más próxima está a más de 500 m; una imagen no disponible
     * ofrece reintentar, una cámara cercana y volver a su tramo (o a los tipos de vía si no tiene PK), en un
     * mensaje nuevo si se venía de una foto.
     */
    @Test
    void explainsDistantSearchesAndUnavailableImages() {
        accept();
        send("A-6 km 10.5");
        assertFalse(screen().contains("esta es la más próxima"), "A 500 m es la del PK: " + screen());
        send("A-6 km 10.6");
        assertTrue(screen().startsWith("🔎 <i>No hay cámara en el PK 10,6; esta es la más próxima.</i>\n"), screen());

        traffic.broken.add("b");
        press("cam:a");
        press("cam:b");
        assertEquals("sendMessage", api.lastScreen().method(), "Desde una foto, mensaje nuevo");
        assertTrue(screen().contains("La imagen no está disponible"));
        assertEquals("cam:b", api.lastScreen().action("Reintentar"));
        String nearby = api.lastScreen().action("Cercana");
        assertTrue(nearby.startsWith("cam:") && !nearby.equals("cam:b"), nearby);
        assertEquals("rng:A6:0", api.lastScreen().action("Atrás"), "Vuelve a su tramo de PK");
        press("cam:b");
        assertEquals("editMessageText", api.lastScreen().method(), "Desde un texto, se edita");

        var noPk = new Camera("z", "C-31", Double.NaN, Direction.UNKNOWN, new GeoPoint(41.3, 2.0), "", "", "u", "SCT");
        traffic.catalog = new CameraCatalog(List.of(camera("a", 10, Direction.UP), noPk));
        traffic.broken.add("z");
        press("cam:z");
        assertEquals("types", api.lastScreen().action("Atrás"), "Sin PK, a los tipos de vía");
        assertTrue(api.lastScreen().buttons().stream().noneMatch(b -> b.contains("Cercana")), "Sin cámaras a 15 km");
    }

    /**
     * Un botón de una versión anterior del teclado avisa y muestra el menú (o la bienvenida si no se ha
     * aceptado el aviso de uso); pasado el límite de consultas por minuto, los botones solo responden con un
     * aviso.
     */
    @Test
    void answersOutdatedAndThrottledButtons() {
        send("/start");
        api.clear();
        press("menu");
        assertTrue(screen().contains("Uso responsable"), "Sin aceptar el aviso, la bienvenida");
        pressRaw("1:menu");
        assertEquals("Este botón ya no está disponible. Te muestro el menú.", api.toasts().getLast());
        assertTrue(screen().contains("Uso responsable"));

        pressLabel("Entendido");
        api.clear();
        pressRaw("1:menu");
        assertEquals("sendMessage", api.lastScreen().method(), "El menú, en un mensaje nuevo");
        assertTrue(screen().contains("¿Qué quieres consultar?"));

        clock.set(clock.get().plusSeconds(120)); // Minuto nuevo: el contador empieza de cero.
        bot.rateLimit = 1;
        api.clear();
        press("help");
        assertTrue(api.toasts().stream().noneMatch(x -> x.startsWith("⏳")), "La primera, dentro del límite");
        int screens = api.calls.size();
        press("menu");
        assertEquals("⏳ Has hecho muchas consultas seguidas. Espera un minuto, por favor.", api.toasts().getLast());
        assertTrue(api.calls.subList(screens, api.calls.size()).stream()
                .allMatch(c -> c.method().equals("answerCallbackQuery")), "No cambia la pantalla");
    }

    /**
     * La lista de favoritos vacía ofrece buscar cámaras; «Ver todas» aparece solo con más de un favorito, y
     * los tramos se distinguen de las cámaras.
     */
    @Test
    void listsFavoritesWithTheirKinds() {
        accept();
        send("/favoritos");
        assertEquals("types", api.lastScreen().action("Cámaras"), "Vacía: ofrece buscar cámaras");
        assertEquals("loc:favs:0", api.lastScreen().action("Cerca"));

        users.addFavorite(USER, "A-6 · PK 10", "a", "A6", 10, 10);
        send("/favoritos");
        assertTrue(api.lastScreen().buttons().stream().noneMatch(b -> b.endsWith(":fall")), "Con uno no hay «Ver todas»");
        assertTrue(api.lastScreen().buttons().stream().anyMatch(b -> b.startsWith("📷 A-6 · PK 10")));

        users.addFavorite(USER, "A-6 · PK 0–50", "", "A6", 0, 50);
        send("/favoritos");
        assertTrue(api.lastScreen().buttons().stream().anyMatch(b -> b.endsWith(":fall")), "Con dos, «Ver todas»");
        assertTrue(api.lastScreen().buttons().stream().anyMatch(b -> b.startsWith("🛣️ A-6 · PK 0–50")), "Tramo");
    }

    /** Con un registro de consultas, se anota quién pide qué, en orden; sin él, no se guarda nada. */
    @Test
    void recordsWhatEachUserAsksFor() {
        var recorded = new ArrayList<String>();
        bot.setActivityLog((at, user, username, request) -> recorded.add(user + " " + request));
        accept();
        send("A-6 km 20");
        press("cam:a");
        press("noop");
        location(40.42, -3.70);
        assertEquals(List.of(USER + " /start", USER + " Acepta el aviso de uso", USER + " «A-6 km 20»",
                USER + " Cámara A-6 PK 10,0", USER + " Ubicación 40.420, -3.700"), recorded);
    }

    /**
     * Quien no tiene permiso recibe un aviso claro y nada más, ni pantallas ni alertas, aunque haya usado el
     * bot antes o sea administrador; con permiso, el bot funciona sin decir nada.
     */
    @Test
    void tellsUsersWithoutPermissionThatTheyCannotUseTheBot() throws Exception {
        accept();
        var recorded = new ArrayList<String>();
        bot.setActivityLog((at, user, username, request) -> recorded.add(request));
        bot.setAccessPolicy(user -> user != USER);
        send("/menu");
        assertTrue(screen().contains("No tienes permiso"), screen());
        location(40.42, -3.70);
        assertEquals(List.of("⛔ Sin permiso", "⛔ Sin permiso"), recorded, "Ni su texto ni su ubicación");
        api.clear();
        press("menu");
        assertTrue(screen().contains("No tienes permiso"), screen());
        assertEquals(1, api.count("answerCallbackQuery"), "Se cierra la espera del botón");
        assertEquals(1, api.calls.stream().filter(c -> c.method().startsWith("send")
                || c.method().startsWith("edit")).count(), "Solo el aviso");

        var closure = List.of(incident("i9", "A-6", 12, 14, IncidentType.CLOSURE,
                new GeoPoint(40.55, -3.83)));
        api.clear();
        bot.deliverWarning(USER, closure, Set.of(), 0);
        assertEquals(0, api.calls.size(), "Sin avisos de incidencias");

        bot.setAccessPolicy(user -> false);
        send(ADMIN, "/start");
        assertTrue(screen().contains("No tienes permiso"), "Las listas también valen para los administradores");

        bot.setAccessPolicy(user -> true);
        send("/menu");
        assertFalse(screen().contains("No tienes permiso"), screen());
        api.clear();
        bot.deliverWarning(USER, closure, Set.of(), 0);
        assertTrue(api.calls.size() > 0, "Con permiso, el aviso sí llega");
    }

    /** Pulsa un botón con los datos tal cual, sin la versión actual del teclado. */
    private void pressRaw(String data) {
        update("callback_query", Map.of("id", "cb" + nextUpdate, "from", Map.of("id", USER),
                "data", data, "message", message(USER)));
    }

    /**
     * Dentro de un grupo se puede borrar una sola cámara (el grupo sigue) o el grupo entero con sus
     * favoritos, siempre con confirmación; «Cancelar» vuelve al grupo.
     */
    @Test
    void removesOneFavoriteOrAWholeGroup() {
        accept();
        send("/cerca");
        location(40.42, -3.70);
        pressLabel("Guardar en un grupo");
        pressLabel("PK 10");
        pressLabel("PK 20 ⬆️");
        pressLabel("Continuar");
        pressLabel("Trabajo");
        long group = users.groups(USER).getFirst().id();
        press("fd:" + users.favorites(USER).getFirst().id());
        assertTrue(screen().contains("¿Eliminar"));
        assertEquals("fg:" + group, api.lastScreen().action("Cancelar"), "Cancelar vuelve al grupo");

        pressLabel("🗑 Sí");
        assertEquals(1, users.favorites(USER).size());
        assertTrue(screen().contains("<b>Trabajo</b> · 1 cámara"), "Se borra una cámara y el grupo sigue");
        assertTrue(api.lastScreen().buttons().stream().anyMatch(b -> b.contains("🗑") && b.contains("fd:")),
                "Cada cámara del grupo tiene su botón de borrar");

        users.addAlarm(USER, "07:30", "12345", users.favorites(USER).stream().map(f -> f.id()).toList());
        pressLabel("Eliminar grupo");
        assertTrue(screen().contains("¿Eliminar el grupo «Trabajo» (1 favorito)?"),
                "Confirmación con el número de favoritos");
        assertEquals("fg:" + group, api.lastScreen().action("Cancelar"));
        pressLabel("🗑 Sí");
        assertTrue(users.groups(USER).isEmpty() && users.favorites(USER).isEmpty(), "Grupo y favoritos eliminados");
        assertTrue(users.alarms(USER).isEmpty(), "La alerta que solo tenía esos favoritos se elimina");
        assertTrue(api.toasts().getLast().contains("Grupo «Trabajo» eliminado (1 favorito)"));
    }

    /**
     * Desde la ficha de una cámara se puede guardar en un grupo (nuevo o existente); «Atrás» vuelve a la
     * cámara y, si ya era favorita de otro grupo, se mueve.
     */
    @Test
    void savesTheViewedCameraInAGroup() {
        accept();
        press("cam:b");
        pressLabel("Guardar en un grupo");
        assertTrue(screen().contains("<b>Guardar en un grupo</b>") && screen().contains("Cámara:"));
        assertEquals("cam:b", api.lastScreen().action("Atrás"), "Atrás vuelve a la cámara");
        pressLabel("Casa");
        assertTrue(api.toasts().getLast().contains("Guardado en «Casa»"));
        assertTrue(screen().contains("<b>Casa</b> · 1 cámara"));

        press("cam:b");
        pressLabel("Guardar en un grupo");
        assertTrue(screen().contains("Ya está en otro grupo"), "Avisa de que se moverá");
        pressLabel("Trabajo");
        assertEquals(1, users.favorites(USER).size(), "No se duplica el favorito");
        assertEquals("Trabajo", users.groups(USER).getFirst().name(), "Se movió (y «Casa», vacío, desaparece)");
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

    /**
     * Crea una alerta con días sueltos y hora de botón, envía sus cámaras desde la lista y la borra; un botón
     * de una alerta ya borrada vuelve a la lista.
     */
    @Test
    void managesAlertsFromTheirButtons() {
        accept();
        press("cam:b");
        pressLabel("Guardar");
        send("/alertas");
        pressLabel("Nueva alerta");
        pressLabel("PK 20");
        press("afp:0");
        pressLabel("Continuar");
        press("ad");
        press("adt:1");
        press("adt:3");
        press("atime");
        assertTrue(screen().contains("paso 3 de 3"), screen());
        press("atm:7:40");
        var alarm = users.alarms(USER).getFirst();
        assertEquals("13", alarm.days());
        api.clear();
        press("alalb:" + alarm.id());
        assertEquals(1, api.count("sendPhoto") + api.count("sendMediaGroup"), "Envía las cámaras de la alerta");
        press("adel:" + alarm.id());
        assertTrue(users.alarms(USER).isEmpty());
        press("alalb:" + alarm.id());
        assertTrue(screen().contains("no tienes alertas"), "Una alerta borrada lleva a la lista: " + screen());
    }

    /** Un botón mal formado no deja al usuario sin respuesta: recibe el aviso de error con el botón de menú. */
    @Test
    void answersWithAnErrorWhenAButtonFails() {
        accept();
        press("at:no-es-un-numero");
        assertTrue(screen().contains("No he podido completar la consulta"), screen());
        assertTrue(api.lastScreen().action("Menú") != null);
    }

    /**
     * Con el carril del usuario ocupado, se admiten {@link BotController#MAX_QUEUED_PER_USER} pulsaciones en
     * espera; las siguientes se descartan con una notificación, y las admitidas se atienden al quedar libre.
     */
    @Test
    void discardsButtonsBeyondTheQueueLimit() throws Exception {
        accept();
        var busy = new java.util.concurrent.CountDownLatch(1);
        bot.submit(USER, () -> {
            try {
                busy.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        for (int n = 0; n <= BotController.MAX_QUEUED_PER_USER; n++) {
            var m = message(USER);
            bot.enqueue(TelegramClient.JSON.valueToTree(Map.of("update_id", nextUpdate++, "callback_query",
                    Map.of("id", "q" + n, "from", Map.of("id", USER), "data", Keyboard.VERSION + ":menu",
                            "message", m))));
        }
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            while (api.toasts().stream().noneMatch(t -> t.contains("muchas consultas seguidas"))) {
                Thread.onSpinWait();
            }
        }, "Se avisa de que hay demasiadas");
        busy.countDown();
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            while (api.count("editMessageText") + api.count("sendMessage") < BotController.MAX_QUEUED_PER_USER) {
                Thread.onSpinWait();
            }
        }, "Las pulsaciones admitidas se atienden");
    }

    /**
     * El aviso de «demasiadas consultas» a un usuario saturado no se envía desde el hilo que recibe las
     * actualizaciones: si Telegram tarda en responderlo, los demás usuarios siguen atendidos.
     */
    @Test
    void aSaturatedUserDoesNotHoldUpOthers() throws Exception {
        var ackGate = new java.util.concurrent.CountDownLatch(1);
        MessageGateway slowAcks = (method, fields, uploads) -> {
            if (method.equals("answerCallbackQuery") && "extra".equals(fields.get("callback_query_id"))) {
                ackGate.await(); // Telegram no responde al aviso de saturación.
            }
            return api.call(method, fields, uploads);
        };
        var busy = new java.util.concurrent.CountDownLatch(1);
        try (var other = new BotController(new Messenger(slowAcks), traffic, users, traffic, Set.of(ADMIN),
                clock::get)) {
            other.submit(USER, () -> {
                try {
                    busy.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
                for (int n = 0; n <= BotController.MAX_QUEUED_PER_USER; n++) {
                    String id = n == BotController.MAX_QUEUED_PER_USER ? "extra" : "q" + n;
                    other.enqueue(TelegramClient.JSON.valueToTree(Map.of("update_id", nextUpdate++,
                            "callback_query", Map.of("id", id, "from", Map.of("id", USER),
                                    "data", Keyboard.VERSION + ":menu", "message", message(USER)))));
                }
                var m = message(2);
                m.put("text", "/start");
                other.enqueue(TelegramClient.JSON.valueToTree(Map.of("update_id", nextUpdate++, "message", m)));
                while (api.calls.stream().noneMatch(c -> c.method().equals("sendMessage")
                        && Long.valueOf(2).equals(((Number) c.fields().get("chat_id")).longValue()))) {
                    Thread.onSpinWait();
                }
            }, "Otro usuario se atiende aunque el aviso de saturación no haya salido");
            ackGate.countDown();
            busy.countDown();
        }
    }

    /** La ayuda cita el nombre de usuario real del bot para el modo inline. */
    @Test
    void helpUsesTheBotUsername() {
        bot.setBotUsername("otro_bot");
        bot.setBotUsername(" ");
        accept();
        send("/ayuda");
        assertTrue(screen().contains("@otro_bot"), screen());
    }

    /** {@code /start} da la bienvenida; con parámetro (desde el modo inline) lleva directamente al menú. */
    @Test
    void startsWithWelcomeOrMenu() {
        accept();
        send("/start");
        assertTrue(screen().contains("Te damos la bienvenida"), screen());
        send("/start inline");
        assertFalse(screen().contains("Te damos la bienvenida"), screen());
        assertTrue(api.lastScreen().action("Cerca de mí") != null, "Menú principal");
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
        clock.set(NOW.plus(BotController.SESSION_IDLE));
        bot.housekeeping();
        press("near");
        assertTrue(screen().contains("Cámaras más cercanas"), "Justo en el límite, la sesión sigue: " + screen());
        clock.set(NOW.plus(BotController.SESSION_IDLE.multipliedBy(2)).plusSeconds(1));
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
     * Un municipio, escrito sin más o tras {@code /cerca}, muestra lo que hay a su alrededor; si varios se
     * llaman igual, se elige.
     * La ubicación enviada después vuelve a ser «Cerca de ti».
     */
    @Test
    void showsWhatIsNearAMunicipality() {
        accept();
        send("Madrid");
        assertTrue(screen().contains("Cerca de Madrid"), screen());
        assertTrue(screen().contains("Incidencias graves"), "Accidente en la M-30 dentro del radio");
        pressLabel("Paneles");
        pressLabel("Atrás");
        assertTrue(screen().contains("Cerca de Madrid"), "«Atrás» vuelve al mismo municipio");

        send("/cerca mieres");
        assertTrue(screen().contains("Hay 2 municipios llamados «mieres»"));
        pressLabel("Mieres (Asturias)");
        assertTrue(screen().contains("Cerca de Mieres (Asturias)"));

        send("/cerca alcala");
        assertTrue(screen().contains("Estos son los 8 con más habitantes"));
        assertTrue(api.lastScreen().buttons().getFirst().startsWith("Alcalá de Henares (Madrid) => "),
                "El más poblado primero");
        assertEquals(9, api.lastScreen().buttons().size(), "8 municipios y «Menú»");

        send("/cerca xyzzy");
        assertTrue(screen().contains("No encuentro ningún municipio llamado «xyzzy»"));
        send("/carreteras getafe");
        assertTrue(screen().contains("Cerca de Getafe (Madrid)"), "Lo que no es carretera se busca como municipio");
        send("/carreteras A-6");
        assertTrue(screen().contains("Elige un tramo"), "Las carreteras, primero");

        send("/cerca");
        location(40.43, -3.71);
        assertTrue(screen().contains("Cerca de ti"));
        assertTrue(!screen().contains("Cerca de Getafe"));
    }

    /**
     * En movimiento se pide confirmar el modo acompañante; tras confirmarlo se envía lo pedido y no se vuelve
     * a preguntar en la misma ubicación en directo.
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

    /**
     * Telegram guarda su copia de cada imagen inline por dirección: la dirección cambia cada 2 minutos para
     * que no sirva una foto antigua.
     */
    @Test
    void sharesCurrentImagesInline() {
        accept();
        update("inline_query", Map.of("id", "q1", "from", Map.of("id", USER), "query", "A-6 km 30"));
        var first = (Map<?, ?>) ((List<?>) api.last().fields().get("results")).getFirst();
        String url = first.get("photo_url").toString();
        assertTrue(url.startsWith("https://example.test/c.jpg?vv="), url);
        assertEquals(url, first.get("thumbnail_url"));

        clock.set(NOW.plusSeconds(InlineSearch.IMAGE_VERSION_SECONDS));
        update("inline_query", Map.of("id", "q2", "from", Map.of("id", USER), "query", "A-6 km 30"));
        var later = (Map<?, ?>) ((List<?>) api.last().fields().get("results")).getFirst();
        assertNotEquals(url, later.get("photo_url"), "Dos minutos después, otra dirección");
        assertEquals("https://x.test/a.jpg?k=1&vv=7", InlineSearch.versionedUrl("https://x.test/a.jpg?k=1", 840));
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
        assertInOrder(screen(), "Accidente", "Obras");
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
        send("/incidencias A-6");
        assertTrue(screen().contains("PK 12–14"), "El comando con carretera va directo a sus incidencias");
        send("/incidencias madrid");
        assertTrue(screen().contains("Incidencias en Madrid"), "O a las de la provincia");
    }

    /** Avisa de las incidencias graves nuevas en los favoritos, no de las que ya existían. */
    @Test
    void notifiesNewSevereIncidentsOnFavorites() {
        accept();
        press("segfav:A6:0");
        send("/ajustes");
        pressLabel("Avisos: desactivados");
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

    /** Una pantalla sin botón de álbum no deja sin servicio el botón de álbum de un mensaje anterior. */
    @Test
    void keepsTheLastAlbumWhenAScreenHasNone() {
        accept();
        send("/camaras");
        pressLabel("Autopistas");
        pressLabel("A-6 (5)");
        pressLabel("PK 0–50");
        pressLabel("Creciente (3)");
        String album = api.lastScreen().action("Ver en álbum");
        send("/ruta");
        send("36.10,-5.40 / 36.20,-5.50"); // Lejos de todas las cámaras: la ruta no ofrece álbum.
        assertTrue(screen().contains("0 cámaras"), screen());
        press(album);
        assertEquals(1, api.count("sendMediaGroup"), "El álbum anterior sigue disponible");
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
        assertTrue(described.matches("IllegalStateException en BotControllerTest\\.describesErrorsWithoutUserText:\\d+"
                + " ← causa: NumberFormatException en BotControllerTest\\.describesErrorsWithoutUserText:\\d+"),
                "Cada error con la primera línea del bot: " + described);

        Throwable chain = new IllegalStateException();
        for (int i = 0; i < 30; i++) {
            chain = new IllegalStateException(chain);
        }
        String longest = BotController.describe(chain);
        assertTrue(longest.length() >= 300 && longest.length() < 400, "Se corta pasados 300 caracteres: " + longest);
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
     * Los botones de una lista anterior (álbum, guardar en un grupo) se reconocen como caducados en lugar de
     * actuar sobre otra lista; y las acciones lentas confirman la pulsación antes de descargar las imágenes.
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

    /**
     * El indicador «enviando foto…» viaja mientras se descargan las imágenes, pero siempre llega antes que la
     * respuesta; si la imagen está en caché no se envía.
     * Las imágenes de un álbum se descargan a la vez y conservan su orden.
     */
    @Test
    void sendsTheIndicatorInParallelAndDownloadsAlbumsTogether() {
        accept();
        api.clear();
        press("cam:a");
        var methods = api.calls.stream().map(RecordingGateway.Call::method).toList();
        assertInOrder(methods, "sendChatAction", "sendPhoto");

        traffic.fresh.add("b");
        api.clear();
        press("cam:b");
        assertEquals(0, api.count("sendChatAction"), "Imagen en caché: respuesta inmediata, sin indicador");
        assertEquals(1, api.count("editMessageMedia") + api.count("sendPhoto"));

        var many = new ArrayList<es.vistavial.domain.Camera>();
        for (int i = 0; i < 10; i++) {
            many.add(camera("m" + i, 100 + i, Direction.UP));
        }
        traffic.catalog = new es.vistavial.application.CameraCatalog(many);
        many.forEach(c -> users.addFavorite(USER, "Cámara " + c.id(), c.id(), "A6", c.pk(), c.pk()));
        traffic.broken.add("m3");
        api.clear();
        press("fall");
        var album = api.calls.stream().filter(c -> c.method().equals("sendMediaGroup")).findFirst().orElseThrow();
        var order = album.uploads().values().stream().map(String::new).toList();
        assertEquals(List.of("m0", "m1", "m2", "m4", "m5", "m6", "m7", "m8", "m9"), order,
                "Orden del álbum sin la cámara no disponible");
        assertTrue(screen().contains("1 imagen no estaba disponible"), screen());
        methods = api.calls.stream().map(RecordingGateway.Call::method).toList();
        assertInOrder(methods, "sendChatAction", "sendMediaGroup");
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

    /**
     * Una cámara sin punto kilométrico se guarda con PK 0, que no es su posición: sus avisos se buscan
     * alrededor de la cámara, no junto al origen de la carretera.
     * Las cámaras con PK siguen buscándose por carretera y PK.
     */
    @Test
    void favoriteCamerasWithoutKilometrePointUseTheirPosition() {
        var where = new GeoPoint(43.30, -2.00);
        var noPk = new Camera("eus-9", "GI-20", Double.NaN, Direction.UNKNOWN, where, "", "", "u", "Gobierno Vasco");
        var catalog = new CameraCatalog(List.of(noPk, camera("a", 10, Direction.UP)));
        var favorite = new es.vistavial.ports.UserRepository.Favorite(1, "GI-20", "eus-9", "GI20", 0, 0);
        var nearby = new Incident("n", "GI-20", Double.NaN, Double.NaN, Direction.UNKNOWN, new GeoPoint(43.31, -2.01),
                "", "", IncidentType.CLOSURE, List.of("roadClosed"), Severity.UNKNOWN, null, null, "", "Gobierno Vasco");
        var atOrigin = new Incident("o", "GI-20", 0, 1, Direction.UNKNOWN, new GeoPoint(43.10, -2.40), "", "",
                IncidentType.CLOSURE, List.of("roadClosed"), Severity.UNKNOWN, null, null, "", "Gobierno Vasco");
        assertTrue(BotController.affects(favorite, nearby, catalog), "Corte a 1,4 km de la cámara");
        assertFalse(BotController.affects(favorite, atOrigin, catalog), "El PK 0 de la carretera no es la cámara");

        var withPk = new es.vistavial.ports.UserRepository.Favorite(2, "A-6", "a", "A6", 10, 10);
        assertTrue(BotController.affects(withPk, incident("x", "A-6", 12, 12, IncidentType.CLOSURE, null), catalog));

        var notLoaded = CameraCatalog.empty(); // Arranque con el catálogo vasco aún sin cargar.
        assertFalse(BotController.affects(favorite, atOrigin, notLoaded), "Sin la cámara no se toma el PK 0 como real");
        assertTrue(BotController.affects(withPk, incident("x", "A-6", 12, 12, IncidentType.CLOSURE, null), notLoaded),
                "Un favorito con PK sigue funcionando por carretera y PK");
    }

    /**
     * La antigüedad de los datos es la de la fuente de cada zona: si la del Servei Català de Trànsit lleva 40
     * minutos sin leerse, Barcelona aparece desactualizada aunque el parte de la DGT sea reciente, y Madrid
     * no.
     */
    @Test
    void showsTheAgeOfEachRegionsOwnSource() {
        traffic.regionalUpdated = NOW.minusSeconds(40 * 60);
        accept();
        send("/cerca");
        location(41.39, 2.17);
        assertTrue(screen().contains("datos de hace 40 min") && screen().contains("desactualizados"), screen());
        send("/cerca");
        location(40.42, -3.70);
        assertTrue(screen().contains("datos de hace 2 min") && !screen().contains("desactualizados"), screen());
    }

    /** En una carretera con cámaras con y sin PK, las que no lo tienen se eligen con su propio botón. */
    @Test
    void offersCamerasWithoutKilometrePointOnMixedRoads() {
        var noPk = new Camera("x", "A-6", Double.NaN, Direction.UNKNOWN, new GeoPoint(40.45, -3.75), "Puente", "",
                "https://example.test/x.jpg", "DGT");
        var other = new Camera("y", "A-6", Double.NaN, Direction.UNKNOWN, new GeoPoint(40.46, -3.76), "Túnel", "",
                "https://example.test/y.jpg", "DGT");
        traffic.catalog = new CameraCatalog(List.of(camera("a", 10, Direction.UP), noPk, other));
        accept();
        send("A-6");
        assertTrue(screen().contains("3 cámaras"), screen());
        pressLabel("Sin punto kilométrico · 2");
        assertTrue(screen().contains("2 cámaras sin punto kilométrico"), screen());
        assertEquals(2, api.lastScreen().buttons().stream().filter(b -> b.contains("cam:")).count(),
                api.lastScreen().buttons().toString());
        press("cam:x");
        assertTrue(api.lastScreen().method().matches("sendPhoto|editMessageMedia"), "Se abre la cámara elegida");
    }

    /**
     * En Cataluña y el País Vasco los datos son de sus organismos: «Cerca de mí», sus incidencias, los
     * paneles y las cámaras explican qué funciona distinto del resto de España; en el resto de España no se
     * muestra ningún aviso.
     */
    @Test
    void explainsCataloniaAndTheBasqueCountry() {
        var sctCamera = new Camera("sct-1", "C-31", 5, Direction.UNKNOWN, new GeoPoint(41.39, 2.17), "", "",
                "https://example.test/sct.jpg", "Servei Català de Trànsit");
        traffic.catalog = new CameraCatalog(List.of(sctCamera, camera("a", 10, Direction.UP)));
        traffic.incidents = List.of(new Incident("s1", "C-31", 5, 6, Direction.UNKNOWN, new GeoPoint(41.395, 2.175),
                "BARCELONA", "Barcelona", IncidentType.CONGESTION, List.of("abnormalTraffic"), Severity.UNKNOWN, null,
                null, "", "Servei Català de Trànsit"));
        accept();
        send("/cerca");
        location(41.39, 2.17);
        assertTrue(screen().contains("<b>Cataluña</b>") && screen().contains("no indican la gravedad"), screen());
        pressLabel("Incidencias (1)");
        assertTrue(screen().contains("Fuente: Servei Català de Trànsit"), screen());
        assertTrue(screen().contains("<b>Cataluña</b>"), "El aviso también acompaña a la lista");

        send("/cerca");
        location(41.39, 2.17);
        pressLabel("Paneles");
        assertTrue(screen().contains("no publica los mensajes de sus paneles"), screen());

        send("/cerca");
        location(41.39, 2.17);
        pressLabel("C-31");
        assertTrue(screen().contains("no indica hacia qué sentido"), screen());

        send("/cerca");
        location(43.26, -2.93);
        assertTrue(screen().contains("<b>País Vasco</b>") && screen().contains("Bilbao"), screen());

        send("/cerca");
        location(40.42, -3.70);
        assertFalse(screen().contains("Diferencias con el resto de España"), "Ningún aviso en el resto de España");
    }

    // ---------------------------------------------------------------- Accidentes

    /**
     * Accidente de prueba en la A-6 en sentido creciente, en la posición de las cámaras de prueba de ese PK.
     *
     * @param id identificador
     * @param pk punto kilométrico
     * @param start inicio
     * @return el accidente
     */
    private static Incident accident(String id, double pk, Instant start) {
        return new Incident(id, "A-6", pk, pk, Direction.UP, new GeoPoint(40.42 + pk / 150, -3.70 - pk / 150),
                "LAS ROZAS DE MADRID", "MADRID", IncidentType.ACCIDENT, List.of("accident"), Severity.HIGH, start,
                null, "", "DGT");
    }

    /** Tres accidentes: uno junto a una cámara, otro a 5 km de la más próxima y el de la M-30, sin cámaras cerca. */
    private void threeAccidents() {
        traffic.incidents = List.of(
                incident("i1", "A-6", 12, 14, IncidentType.ROADWORKS, new GeoPoint(40.55, -3.83)),
                accident("near", 21, NOW.minusSeconds(600)),
                accident("far", 35, NOW.minusSeconds(3600)),
                traffic.incidents.get(1)); // M-30 PK 3, desde la mañana.
    }

    /**
     * «Accidentes» lista solo los accidentes, del más reciente al más antiguo, con la distancia a su cámara
     * más próxima; al pulsar uno cercano llega su foto con la ficha en el pie, y el álbum reúne las cámaras
     * de la zona.
     */
    @Test
    void showsEachAccidentWithItsClosestCamera() {
        threeAccidents();
        accept();
        send("/menu");
        pressLabel("Accidentes (3)");
        assertTrue(screen().contains("Accidentes activos en las carreteras de España: <b>3</b>"), screen());
        pressLabel("Toda España (3)");
        String list = screen();
        assertFalse(list.contains("Obras"), "Solo accidentes");
        assertInOrder(list, "PK 21", "PK 35", "M-30"); // Del más reciente al más antiguo.
        assertTrue(list.contains("hace 10 min") && list.contains("📷 a 1 km"), list);
        assertTrue(list.contains("sin cámara cerca"), "La M-30 no tiene cámaras a menos de 10 km: " + list);

        pressLabel("A-6 PK 21");
        var photo = api.lastScreen();
        assertTrue(photo.method().equals("sendPhoto") || photo.method().equals("editMessageMedia"), photo.method());
        assertTrue(photo.text().contains("Accidente") && photo.text().contains("PK 20")
                && photo.text().contains("a 1 km del accidente"), photo.text());
        assertTrue(photo.buttons().stream().anyMatch(b -> b.contains("Cámaras de la zona (2)")),
                "PK 20 y PK 30 en sentido creciente: " + photo.buttons());
        long photos = api.count("sendPhoto") + api.count("editMessageMedia");
        pressLabel("Actualizar");
        assertEquals(photos + 1, api.count("sendPhoto") + api.count("editMessageMedia"));
        assertTrue(traffic.refreshed.contains("b"), "Actualizar pide la imagen al servidor");

        pressLabel("Cámaras de la zona");
        assertEquals(1, api.count("sendMediaGroup"));
        assertTrue(screen().contains("2 imágenes"), screen());
        pressLabel("Atrás");
        assertTrue(screen().contains("Accidentes en toda España"), "Vuelve a la lista: " + screen());
    }

    /**
     * Si la imagen de la cámara de un accidente no está disponible, se muestra la ficha con «Reintentar» y
     * las demás cámaras de la zona; si el usuario se desplaza, se le pregunta antes si viaja como
     * acompañante.
     */
    @Test
    void handlesUnavailableImagesAndMovingUsersOnAccidents() {
        threeAccidents();
        accept();
        send("/accidentes");
        pressLabel("Toda España (3)");
        String accident = api.lastScreen().action("A-6 PK 21");
        traffic.broken.add("b");
        press(accident);
        assertTrue(screen().contains("no está disponible") && screen().contains("Accidente"), screen());
        assertTrue(api.lastScreen().action("Cámaras de la zona (2)") != null);
        traffic.broken.clear();
        pressLabel("Reintentar");
        assertTrue(api.lastScreen().text().contains("a 1 km del accidente"), "Al reintentar llega la foto");

        long t = NOW.getEpochSecond() - 20;
        liveLocation(40.4168, t, t, false);
        liveLocation(40.4200, t, t + 10, true); // ~355 m en 10 s: se desplaza.
        long photos = api.count("sendPhoto") + api.count("editMessageMedia");
        press(accident);
        assertEquals(photos, api.count("sendPhoto") + api.count("editMessageMedia"), "Sin consentimiento, sin foto");
        assertTrue(screen().contains("acompañante"), screen());
        pressLabel("Acompañante, no conduzco");
        assertEquals(photos + 1, api.count("sendPhoto") + api.count("editMessageMedia"), "Tras confirmar, la foto");
    }

    /**
     * Si la cámara más próxima está a más de 3 km, se muestra la ficha y se ofrece verla con su distancia;
     * sin cámaras a menos de 10 km, solo la ficha.
     */
    @Test
    void offersDistantCamerasOnlyOnRequest() {
        threeAccidents();
        accept();
        send("/accidentes");
        pressLabel("Toda España");
        long photos = api.count("sendPhoto");
        pressLabel("A-6 PK 35");
        assertEquals(photos, api.count("sendPhoto"), "Sin foto a 5 km");
        assertTrue(screen().contains("La cámara más próxima está a 5 km"), screen());
        pressLabel("Ver la más cercana (a 5 km)");
        assertTrue(api.lastScreen().text().contains("a 5 km del accidente"), api.lastScreen().text());

        pressLabel("Atrás");
        pressLabel("M-30");
        assertTrue(screen().contains("No hay ninguna cámara a menos de 10 km"), screen());
    }

    /**
     * {@code /accidentes} con una carretera, una provincia o un municipio va directo a esa lista; con un
     * nombre desconocido, lo explica.
     * También se buscan cerca de la ubicación enviada.
     */
    @Test
    void findsAccidentsByRoadProvinceTownAndLocation() {
        threeAccidents();
        accept();
        send("/accidentes A-6");
        assertTrue(screen().contains("Accidentes en la A-6") && screen().contains("2 accidentes"), screen());
        assertInOrder(screen(), "PK 21", "PK 35"); // Por PK.
        send("/accidentes madrid");
        assertTrue(screen().contains("Accidentes en Madrid") && screen().contains("3 accidentes"), screen());
        send("/accidentes Las Rozas de Madrid");
        assertTrue(screen().contains("Accidentes cerca de Las Rozas de Madrid"), screen());
        send("/accidentes Xyzzy");
        assertTrue(screen().contains("No encuentro ninguna carretera"), screen());

        send("/accidentes");
        pressLabel("Cerca de mí");
        location(40.42 + 21 / 150.0, -3.70 - 21 / 150.0);
        assertTrue(screen().contains("Accidentes en 25 km a la redonda") && screen().contains("PK 21"), screen());
        assertInOrder(screen(), "PK 21", "M-30"); // Del más cercano al más lejano.
    }

    /** La cámara de un accidente se guarda en favoritos, y entonces el accidente figura en «En mis favoritos». */
    @Test
    void savesTheAccidentCameraAndListsAccidentsOnFavourites() throws Exception {
        threeAccidents();
        accept();
        send("/accidentes");
        assertTrue(api.lastScreen().buttons().stream().anyMatch(b -> b.contains("En mis favoritos (0)")),
                api.lastScreen().buttons().toString());
        pressLabel("Toda España");
        pressLabel("A-6 PK 21");
        pressLabel("Guardar en favoritos");
        assertEquals(List.of("b"), users.favorites(USER).stream().map(f -> f.camera()).toList());
        var marked = api.calls.stream().filter(c -> c.method().equals("editMessageReplyMarkup")).reduce((x, y) -> y)
                .orElseThrow();
        assertTrue(marked.buttons().stream().anyMatch(x -> x.contains("Guardada en favoritos")), "Botón marcado");
        send("/accidentes");
        pressLabel("En mis favoritos (1)"); // Solo el PK 21 está a menos de 5 km del PK 20.
        assertTrue(screen().contains("Accidentes en tus favoritos") && screen().contains("PK 21")
                && !screen().contains("PK 35") && !screen().contains("M-30"), screen());
    }

    /**
     * Un accidente que obliga a cortar la carretera se clasifica como corte, pero sigue figurando entre los
     * accidentes; las provincias con nombre doble se encuentran por cualquiera de los dos.
     */
    @Test
    void includesAccidentsThatClosedTheRoad() {
        var closure = new Incident("cut", "A-6", 21, 21, Direction.UP, new GeoPoint(40.42 + 21 / 150.0, -3.70 - 21 / 150.0),
                "ELX/ELCHE", "ALACANT/ALICANTE", IncidentType.CLOSURE, List.of("roadClosed", "accident"),
                Severity.HIGHEST, NOW.minusSeconds(300), null, "", "DGT");
        // La misma provincia escrita de otra forma por otra fuente.
        var other = new Incident("other", "N-332", 5, 5, Direction.UP, new GeoPoint(38.3, -0.5), "", "Alicante",
                IncidentType.ACCIDENT, List.of("accident"), Severity.HIGH, NOW.minusSeconds(60), null, "", "SCT");
        traffic.incidents = List.of(closure, other, incident("i1", "A-6", 12, 14, IncidentType.ROADWORKS,
                new GeoPoint(40.55, -3.83)));
        accept();
        send("/menu");
        pressLabel("Accidentes (2)");
        pressLabel("Toda España (2)");
        assertTrue(screen().contains("⛔") && screen().contains("PK 21"), "Con el icono de corte: " + screen());
        send("/accidentes alicante");
        assertTrue(screen().contains("Accidentes en Alacant/Alicante") && screen().contains("2 accidentes"),
                "Con cualquiera de los dos nombres: " + screen());
        send("/incidencias alacant");
        assertTrue(screen().contains("N-332") && screen().contains("A-6"), "También en las incidencias: " + screen());
    }

    /** Un accidente que ya no está en el parte se avisa y lleva a elegir zona otra vez. */
    @Test
    void handlesAccidentsThatAreNoLongerReported() {
        threeAccidents();
        accept();
        send("/accidentes");
        pressLabel("Toda España");
        String action = api.lastScreen().action("A-6 PK 21");
        traffic.incidents = List.of();
        press(action);
        assertTrue(screen().contains("Accidentes activos en las carreteras de España: <b>0</b>"), screen());
        assertTrue(api.calls.stream().anyMatch(c -> c.method().equals("answerCallbackQuery")
                && String.valueOf(c.fields().get("text")).contains("ya no figura")), "Se avisa");
    }

    /**
     * Elección de cámara: la de la carretera y el sentido afectados por PK (0 dentro del tramo), sin pasar a
     * otra vía si la propia tiene cámaras cerca; y, si no las tiene, las de cualquier vía a su alrededor.
     */
    @Test
    void choosesCamerasOnTheSameRoadAndDirection() {
        var catalog = new CameraCatalog(List.of(camera("a", 10, Direction.UP), camera("b", 20, Direction.UP),
                camera("d", 20.2, Direction.DOWN), new Camera("m", "M-40", Double.NaN, Direction.UNKNOWN,
                        new GeoPoint(40.30, -3.60), "", "MADRID", "https://example.test/m.jpg",
                        "DGT")));
        var up = accident("x", 19, NOW);
        assertEquals(List.of("b", "a"), AccidentScreens.camerasFor(up, catalog, 10).stream().map(Camera::id).toList(),
                "Solo el sentido creciente de la A-6, sin la M-40");
        assertEquals(1, AccidentScreens.distanceKm(up, catalog.get("b").orElseThrow()), 1e-9);
        var inside = new Incident("y", "A-6", 19, 21, Direction.UP, up.point(), "", "", IncidentType.ACCIDENT,
                List.of(), Severity.HIGH, NOW, null, "", "DGT");
        assertEquals(0, AccidentScreens.distanceKm(inside, catalog.get("b").orElseThrow()), 1e-9, "Dentro del tramo");
        var elsewhere = new Incident("z", "M-30", 3, 3, Direction.UNKNOWN, new GeoPoint(40.301, -3.601), "", "",
                IncidentType.ACCIDENT, List.of(), Severity.HIGH, NOW, null, "", "DGT");
        assertEquals("m", AccidentScreens.camerasFor(elsewhere, catalog, 10).getFirst().id(),
                "Sin cámaras en su carretera: la más próxima de cualquier vía");
        var down = new Incident("w", "A-6", 10, 10, Direction.DOWN, catalog.get("a").orElseThrow().point(), "", "",
                IncidentType.ACCIDENT, List.of(), Severity.HIGH, NOW, null, "", "DGT");
        assertEquals(List.of("a", "b"), AccidentScreens.camerasFor(down, catalog, 10).stream().map(Camera::id).toList(),
                "Sin cámaras de su sentido a menos de 10 km: las del otro sentido de la A-6, no la M-40");
        assertEquals(AccidentScreens.key(up), AccidentScreens.key(accident("x", 25, NOW)), "Clave estable por id");
    }

    /** Solo un administrador puede pausar los avisos de todos; las estadísticas recuerdan que lo están. */
    @Test
    void letsAdministratorsPauseWarnings() {
        accept();
        send("/pausar_avisos");
        assertFalse(AlertScheduler.warningsPaused(users), "Un usuario cualquiera no puede");
        users.update(ADMIN, es.vistavial.ports.UserRepository.Setting.ACCEPTED, true);
        send(ADMIN, "/pausar_avisos");
        assertTrue(AlertScheduler.warningsPaused(users));
        assertTrue(screen().contains("en pausa"));
        send(ADMIN, "/stats");
        assertTrue(screen().contains("en pausa"));
        send(ADMIN, "/reanudar_avisos");
        assertFalse(AlertScheduler.warningsPaused(users));
        send(ADMIN, "/stats");
        assertFalse(screen().contains("en pausa"));
    }

    /** Con el máximo de favoritos no se guarda ninguno más, ni cámaras sueltas, ni tramos, ni en un grupo. */
    @Test
    void limitsFavoritesPerUser() {
        accept();
        for (int i = 0; i < ScreenGroup.MAX_FAVORITES; i++) {
            users.addFavorite(USER, "F" + i, "x" + i, "A6", i, i);
        }
        press("cam:b");
        press("fav+:b");
        assertTrue(api.toasts().getLast().contains("máximo de 200 favoritos"), api.toasts().getLast());
        press("segfav:A6:0");
        assertTrue(api.toasts().getLast().contains("máximo de 200 favoritos"), api.toasts().getLast());
        press("cam:b");
        pressLabel("Guardar en un grupo");
        pressLabel("Casa");
        assertTrue(api.toasts().getLast().contains("máximo de 200 favoritos"), api.toasts().getLast());
        assertEquals(ScreenGroup.MAX_FAVORITES, users.favorites(USER).size());
    }

    /** Un botón falsificado no guarda un tramo inexistente ni una alerta con días inventados. */
    @Test
    void ignoresForgedButtons() {
        accept();
        press("segfav:INVENTADA:0");
        press("segfav:A6:900");
        assertTrue(users.favorites(USER).isEmpty());
        assertEquals("No hay cámaras en ese tramo", api.toasts().getLast());
        press("segfav:A6:0");
        press("an");
        press("at:" + users.favorites(USER).getFirst().id());
        press("ady:hola");
        press("adt:x");
        press("atm:07:30");
        assertTrue(users.alarms(USER).isEmpty());
    }

    /** Con el máximo de alertas no se crea ninguna más y se explica por qué. */
    @Test
    void limitsAlarmsPerUser() {
        accept();
        long favorite = users.addFavorite(USER, "A-6", "a", "A6", 10, 10);
        for (int i = 0; i < AlertScreens.MAX_ALARMS; i++) {
            users.addAlarm(USER, "07:%02d".formatted(i), "12345", List.of(favorite));
        }
        press("an");
        press("at:" + favorite);
        press("ady:12345");
        press("atm:08:30");
        assertTrue(screen().contains("máximo de 20 alertas"), screen());
        assertEquals(AlertScreens.MAX_ALARMS, users.alarms(USER).size());
    }
}
