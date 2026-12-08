/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.adapters.telegram.Keyboard.Button;
import es.vistavial.application.CameraCatalog;
import es.vistavial.application.Municipalities;
import es.vistavial.domain.Camera;
import es.vistavial.domain.Direction;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.domain.Municipality;
import es.vistavial.domain.Region;
import es.vistavial.domain.Roads;
import es.vistavial.ports.ImageProvider.Snapshot;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Accidentes: una forma rápida de ver los accidentes vigentes (cerca, en los favoritos, en toda España, en
 * una carretera o en una provincia) y, con un toque, la imagen de la cámara más próxima a cada uno.
 *
 * <p>No descarga nada nuevo: es otra forma de mirar el parte de incidencias
 * ({@link es.vistavial.ports.TrafficSource}) y el catálogo de cámaras que el bot ya tiene en memoria.
 * Cuenta como accidente toda incidencia que {@link Incident#accident()} reconoce como tal, también la que ha
 * obligado a cortar la carretera y por eso se clasifica como corte; los demás tipos (obras, retenciones…)
 * siguen solo en {@link IncidentScreens}.
 *
 * <h2>Qué cámara se muestra</h2>
 * La más próxima de la misma carretera y del sentido afectado ({@link #camerasFor}): por PK si los dos lo
 * tienen (una cámara dentro del tramo afectado está a 0 km) y, si no, por distancia en línea recta.
 * Si no hay ninguna cerca, la del otro sentido de la misma carretera y, en último lugar, las de cualquier vía
 * a su alrededor (por ejemplo, en ciudad).
 * Hasta {@link #CLOSE_CAMERA_KM} se muestra la foto directamente; más lejos, hasta {@link #ZONE_CAMERAS_KM},
 * la ficha del accidente ofrece verla indicando a qué distancia está, porque probablemente no se vea el
 * accidente.
 * Más allá no se ofrece ninguna.
 *
 * <h2>Navegación</h2>
 * Cada lista guarda en {@link Session#accidentBack} su propia acción (con la página), y el botón «Atrás» de
 * la foto, de la ficha y del álbum de un accidente vuelve a ella.
 * Antes de enviar una imagen se respeta el modo acompañante ({@link Ctx#needsConsent()}), como en el resto de
 * pantallas con fotos.
 *
 * <h2>Acciones</h2>
 * {@code acc} (elegir zona), {@code acl} (pedir la ubicación), {@code acn:pág}, {@code acf:pág},
 * {@code ace:pág}, {@code acr:VÍA:pág}, {@code acp:PROVINCIA:pág} (listas cercana, en favoritos, de España,
 * de una carretera y de una provincia), {@code acm:MUNICIPIO} (cerca de un municipio elegido entre varios),
 * {@code ac:CLAVE} (foto o ficha de un accidente; desde su propia foto, «Actualizar»), {@code acv:CLAVE}
 * (foto de la cámara aunque esté lejos), {@code aco:CLAVE} (álbum de las cámaras de la zona) y
 * {@code acs:CLAVE} (guardar la cámara en favoritos).
 *
 * <p>Los botones identifican cada accidente por una clave corta ({@link #key}) en lugar de por su
 * identificador, que puede ser largo o contener «:».
 * Si el accidente ya no está en el parte, se avisa y se vuelve a elegir zona.
 */
final class AccidentScreens extends ScreenGroup {

    /** Registro de las imágenes que no se pudieron descargar. */
    private static final Logger log = LoggerFactory.getLogger(AccidentScreens.class);

    /** Distancia máxima de la cámara para mostrar su foto directamente al abrir un accidente. */
    static final double CLOSE_CAMERA_KM = 3;
    /** Distancia máxima de las cámaras que se ofrecen para un accidente (la más próxima y el álbum de la zona). */
    static final double ZONE_CAMERAS_KM = 10;
    /** Cámaras como mucho en el álbum de la zona de un accidente: la más próxima y las siguientes, delante y detrás. */
    static final int ZONE_CAMERAS = 4;
    /** Accidentes por página. */
    static final int PAGE_SIZE = 8;

    /**
     * Crea el grupo de pantallas sobre los servicios compartidos del bot.
     *
     * @param screens servicios compartidos y demás grupos de pantallas
     */
    AccidentScreens(Screens screens) {
        super(screens);
        on("acc", (ctx, a) -> zones(ctx));
        on("acl", (ctx, a) -> askLocation(ctx));
        on("acn", (ctx, a) -> list(ctx, "n", "", Integer.parseInt(a[1])));
        on("acf", (ctx, a) -> list(ctx, "f", "", Integer.parseInt(a[1])));
        on("ace", (ctx, a) -> list(ctx, "e", "", Integer.parseInt(a[1])));
        on("acr", (ctx, a) -> list(ctx, "r", a[1], Integer.parseInt(a[2])));
        on("acp", (ctx, a) -> list(ctx, "p", a[1], Integer.parseInt(a[2])));
        on("acm", (ctx, a) -> municipalityByCode(ctx, a[1]));
        on("ac", (ctx, a) -> open(ctx, a[1], false));
        on("acv", (ctx, a) -> open(ctx, a[1], true));
        on("aco", (ctx, a) -> zoneAlbum(ctx, a[1]));
        on("acs", (ctx, a) -> save(ctx, a[1]));
    }

    // ================================================================ Zonas y listas

    /**
     * Elección de zona: cerca, en los favoritos o en toda España, con el número de accidentes en favoritos y
     * en toda España.
     * El de «Cerca de mí» no se indica porque depende de la ubicación, que se pide al pulsarlo.
     *
     * @param ctx contexto de la acción
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void zones(Ctx ctx) throws Exception {
        var t = ctx.t;
        var all = accidents();
        String text = t.get("accidents.menu", t.integer(all.size()), ctx.v.age(feeds.incidentsPublished(null)));
        out.text(ctx.target.photo() ? ctx.target.asNew() : ctx.target, text, new Keyboard()
                .row(t.get("btn.byLocation"), "acl")
                .row(t.get("btn.accidentsFavorites", t.integer(inFavorites(ctx, all).size())), "acf:0")
                .row(t.get("btn.accidentsSpain", t.integer(all.size())), "ace:0")
                .add(backRow(ctx, "menu")));
    }

    /**
     * Pide la ubicación para la lista de accidentes cercanos; al recibirla se muestra esa lista
     * ({@link NearbyScreens#location(Ctx, GeoPoint, String)}).
     *
     * @param ctx contexto de la acción
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void askLocation(Ctx ctx) throws Exception {
        ctx.s.locationBack = "acc";
        screens.nearby.askLocation(ctx, "accidents");
    }

    /**
     * Lista paginada de accidentes, cada uno con la distancia a su cámara más próxima y un botón para verla.
     * La cámara solo se busca para los accidentes de la página que se muestra.
     * La acción de esta lista y página queda en {@link Session#accidentBack}, para que «Atrás» vuelva aquí
     * desde un accidente.
     *
     * <p>Orden: por distancia a la ubicación en {@code n}, por PK en {@code r} y del más reciente al más
     * antiguo en los demás ({@link #accidents()}).
     *
     * @param ctx contexto de la acción
     * @param mode {@code n} cerca de la última ubicación, {@code f} en los favoritos, {@code e} toda España,
     * {@code r} una carretera o {@code p} una provincia
     * @param filter carretera (clave de {@link Roads#key}) o provincia según {@code mode}; se ignora en los
     * demás
     * @param page página, desde 0
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void list(Ctx ctx, String mode, String filter, int page) throws Exception {
        if (!catalogReady(ctx)) {
            return;
        }
        var t = ctx.t;
        GeoPoint origin = mode.equals("n") ? ctx.s.location : null;
        if (mode.equals("n") && origin == null) {
            askLocation(ctx);
            return;
        }
        Listing listing = listing(ctx, mode, filter, origin);
        List<Incident> list = listing.incidents();
        Optional<Region> region = listing.region();
        String prefix = listing.pagePrefix();
        ctx.s.accidentBack = prefix + page;
        var lines = new ArrayList<String>();
        Instant published = feeds.incidentsPublished(region.orElse(null));
        lines.add(listing.title() + " · " + t.get("data.updated", ctx.v.age(published)));
        lines.add(list.isEmpty() ? t.get("accidents.none") : ctx.v.count(list.size(), "accidents"));
        var keyboard = new Keyboard();
        var catalog = feeds.cameras();
        for (Incident i : page(list, page, PAGE_SIZE)) {
            double km = camerasFor(i, catalog, ZONE_CAMERAS_KM).stream().findFirst()
                    .map(c -> distanceKm(i, c)).orElse(Double.POSITIVE_INFINITY);
            lines.add("");
            lines.add(ctx.v.accidentLine(i, km));
            keyboard.row(ctx.v.accidentButton(i, km), "ac:" + key(i));
        }
        lines.addAll(notes(ctx, list.isEmpty(), region));
        pager(ctx, keyboard, prefix, page, list.size(), PAGE_SIZE);
        if (mode.equals("n")) {
            keyboard.row(t.get("btn.otherLocation"), "acl");
        }
        keyboard.add(backRow(ctx, listing.back()));
        out.text(ctx.target.photo() ? ctx.target.asNew() : ctx.target, String.join("\n", lines), keyboard);
    }

    /**
     * Notas al pie de una lista de accidentes: cómo abrir uno y, en Cataluña y el País Vasco, que la gravedad
     * y el sentido pueden faltar (como en las incidencias).
     *
     * @param ctx contexto de la acción
     * @param empty la lista está vacía
     * @param region comunidad de la lista, si es de una sola
     * @return las líneas, cada una precedida de una en blanco
     */
    private static List<String> notes(Ctx ctx, boolean empty, Optional<Region> region) {
        var notes = new ArrayList<String>();
        if (!empty) {
            notes.add("");
            notes.add(ctx.t.get("accidents.hint"));
        }
        region.ifPresent(r -> {
            notes.add("");
            notes.add(ctx.t.get("coverage." + r.name()));
        });
        return notes;
    }

    /**
     * Accidentes, título y región de la lista {@code mode}.
     *
     * @param ctx contexto de la acción
     * @param mode modo de la lista (véase {@link #list})
     * @param filter carretera o provincia
     * @param origin última ubicación del usuario (modo {@code n})
     * @return la lista
     */
    private Listing listing(Ctx ctx, String mode, String filter, GeoPoint origin) {
        var t = ctx.t;
        return switch (mode) {
            // Ya vienen de la más cercana a la más lejana.
            case "n" -> new Listing(feeds.incidentsNear(origin, ctx.prefs.radiusKm()).stream()
                    .filter(Incident::accident).toList(), ctx.s.locationName == null
                            ? t.get("accidents.titleNear", ctx.prefs.radiusKm())
                            : t.get("accidents.titlePlace", Views.html(ctx.s.locationName)),
                    Region.of(origin), "acn:", "acc");
            case "f" -> new Listing(inFavorites(ctx, accidents()), t.get("accidents.titleFavorites"), Optional.empty(),
                    "acf:", "acc");
            case "r" -> {
                var list = feeds.incidentsOnRoad(filter).stream().filter(Incident::accident)
                        .sorted(Comparator.comparingDouble(Incident::lowPk)).toList();
                String road = list.isEmpty() ? filter : list.getFirst().road();
                yield new Listing(list, t.get("accidents.titleRoad", Views.html(road)), Optional.empty(),
                        "acr:" + filter + ":", "acc");
            }
            case "p" -> new Listing(accidents().stream().filter(i -> sameProvince(i.province(), filter)).toList(),
                    t.get("accidents.titleProvince", Views.html(filter)), Region.ofProvince(filter),
                    "acp:" + filter + ":", "acc");
            default -> new Listing(accidents(), t.get("accidents.titleSpain"), Optional.empty(), "ac" + mode + ":",
                    "acc");
        };
    }

    /**
     * Accidentes de {@code /accidentes} seguido de una zona, que se interpreta en este orden: una carretera
     * con cámaras o incidencias («A-4»; aunque ahora no tenga accidentes, se muestra su lista vacía), una
     * provincia del parte o del catálogo («Madrid», sin distinguir tildes ni mayúsculas) o un municipio
     * («Getafe»: los accidentes en el radio de búsqueda del usuario alrededor de él).
     * Si coinciden varios municipios, se elige entre los más poblados; si no coincide nada, se explica con
     * ejemplos.
     *
     * @param ctx contexto de la acción
     * @param text zona escrita por el usuario
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void search(Ctx ctx, String text) throws Exception {
        String key = Roads.key(text);
        if (feeds.cameras().hasRoad(text) || !feeds.incidentsOnRoad(key).isEmpty()) { // Por índice, sin recorrer el parte.
            list(ctx, "r", key, 0);
            return;
        }
        // Cada nombre distinto se compara una sola vez (hay unas 60 provincias entre miles de incidencias y
        // cámaras).
        // Las provincias con nombre doble («Alacant/Alicante») valen por cualquiera de los dos.
        var province = Stream.concat(feeds.incidents().stream().map(Incident::province),
                        feeds.cameras().all().stream().map(Camera::province))
                .filter(p -> !p.isBlank()).distinct().filter(p -> sameProvince(p, text))
                .findFirst().map(Roads::titleCase);
        if (province.isPresent()) {
            list(ctx, "p", province.get(), 0);
            return;
        }
        var found = Municipalities.spain().search(text);
        if (found.size() == 1) {
            nearMunicipality(ctx, found.getFirst());
            return;
        }
        if (!found.isEmpty()) {
            chooseMunicipality(ctx, text, found, "acm:", backRow(ctx, "acc"));
            return;
        }
        out.text(ctx.target, ctx.t.get("accidents.notFound", Views.html(Views.shorten(text.strip(), 40))),
                back(ctx, "acc"));
    }

    /**
     * Accidentes cerca del municipio elegido entre varios (botón {@code acm:<código INE>}).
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
            zones(ctx);
        }
    }

    /**
     * Guarda el municipio como última ubicación de la sesión y muestra los accidentes de los alrededores.
     *
     * @param ctx contexto de la acción
     * @param m municipio
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void nearMunicipality(Ctx ctx, Municipality m) throws Exception {
        ctx.s.location = m.point();
        ctx.s.locationName = m.label();
        list(ctx, "n", "", 0);
    }

    // ================================================================ Un accidente

    /**
     * Abre un accidente: la foto de la cámara más próxima si está a {@link #CLOSE_CAMERA_KM} o menos y, si
     * no, su ficha con la opción de ver la cámara más próxima indicando su distancia.
     * Pulsado desde la propia foto, actualiza la imagen.
     *
     * @param ctx contexto de la acción
     * @param key clave del accidente ({@link #key})
     * @param anyDistance muestra la foto aunque la cámara esté más lejos de {@link #CLOSE_CAMERA_KM}
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void open(Ctx ctx, String key, boolean anyDistance) throws Exception {
        Optional<Incident> found = find(key);
        if (found.isEmpty()) {
            gone(ctx);
            return;
        }
        Incident i = found.get();
        var cameras = camerasFor(i, feeds.cameras(), ZONE_CAMERAS_KM);
        if (!cameras.isEmpty() && (anyDistance || distanceKm(i, cameras.getFirst()) <= CLOSE_CAMERA_KM)) {
            photo(ctx, i, cameras.getFirst(), cameras.size(), anyDistance ? "acv:" : "ac:");
            return;
        }
        var t = ctx.t;
        var lines = new ArrayList<String>();
        lines.add(ctx.v.incidentCard(i, null));
        lines.add("");
        var keyboard = new Keyboard();
        if (cameras.isEmpty()) {
            lines.add(t.get("accidents.noCameraNear", t.integer((long) ZONE_CAMERAS_KM)));
        } else {
            double km = distanceKm(i, cameras.getFirst());
            lines.add(t.get("accidents.cameraFar", t.number(km)));
            keyboard.row(t.get("btn.accidentCamera", t.number(km)), "acv:" + key);
            if (cameras.size() > 1) {
                keyboard.row(t.get("btn.accidentCameras", cameras.size()), "aco:" + key);
            }
        }
        keyboard.add(backRow(ctx, ctx.s.accidentBack));
        out.text(ctx.target.photo() ? ctx.target.asNew() : ctx.target, String.join("\n", lines), keyboard);
    }

    /**
     * Foto de la cámara de un accidente, con su ficha en el pie ({@link Views#accidentCaption}).
     * Si el usuario se desplaza y no ha confirmado que viaja como acompañante, primero se lo pregunta; se
     * vuelve a comprobar tras la descarga, por si empezó a moverse mientras tanto.
     * Si se pulsa desde la propia foto («Actualizar»), se pregunta al servidor de la cámara si hay una imagen
     * más reciente y se sustituye la foto en el mismo mensaje.
     * Si la imagen no está disponible, se muestra la ficha con la opción de reintentar o de ver las demás
     * cámaras de la zona.
     *
     * @param ctx contexto de la acción
     * @param i accidente
     * @param c cámara
     * @param zoneCameras cámaras de la zona, para el botón del álbum
     * @param action acción que repite esta pantalla ({@code ac:} o {@code acv:}), sin la clave
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void photo(Ctx ctx, Incident i, Camera c, int zoneCameras, String action) throws Exception {
        String key = key(i);
        if (askedConsent(ctx, action + key)) {
            return;
        }
        Snapshot snapshot;
        try {
            snapshot = screens.cameras.download(ctx, c, ctx.target.photo());
        } catch (InterruptedException e) {
            throw e; // Cierre del bot: no es que la imagen no esté disponible.
        } catch (Exception e) {
            log.debug("Imagen no disponible ({}): {}", c.id(), e.toString());
            var keyboard = new Keyboard().row(ctx.t.get("btn.retry"), action + key);
            if (zoneCameras > 1) {
                keyboard.row(ctx.t.get("btn.accidentCameras", zoneCameras), "aco:" + key);
            }
            keyboard.add(backRow(ctx, ctx.s.accidentBack));
            out.text(ctx.target.photo() ? ctx.target.asNew() : ctx.target,
                    ctx.v.incidentCard(i, null) + "\n\n" + ctx.t.get("camera.unavailable", ctx.v.cameraTitle(c)),
                    keyboard);
            return;
        }
        if (askedConsent(ctx, action + key)) {
            return; // Empezó a desplazarse mientras se descargaba la imagen.
        }
        String caption = ctx.v.accidentCaption(i, c, distanceKm(i, c), snapshot.capturedAt(), snapshot.fallback(),
                ctx.passenger());
        out.photo(ctx.target, snapshot.jpeg(), caption, photoKeyboard(ctx, c, zoneCameras, action + key));
    }

    /**
     * Si el usuario se desplaza sin haber confirmado que viaja como acompañante, se lo pregunta en lugar de
     * mostrar la foto; al confirmar, se repite {@code retry}, y «Atrás» vuelve a la lista de accidentes.
     *
     * @param ctx contexto de la acción
     * @param retry acción que se repite tras confirmar
     * @return {@code true} si se ha preguntado (la foto no debe enviarse)
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private boolean askedConsent(Ctx ctx, String retry) throws Exception {
        if (!ctx.needsConsent()) {
            return false;
        }
        ctx.s.albumBack = ctx.s.accidentBack;
        screens.menu.askPassenger(ctx, retry);
        return true;
    }

    /**
     * Botones de la foto de un accidente: actualizar, cámaras de la zona, guardar la cámara, abrir su ficha
     * (con PK anterior y siguiente) y volver a la lista.
     *
     * @param ctx contexto de la acción
     * @param c cámara mostrada
     * @param zoneCameras cámaras de la zona, para el botón del álbum
     * @param refreshAction acción que actualiza la foto
     * @return el teclado
     */
    private Keyboard photoKeyboard(Ctx ctx, Camera c, int zoneCameras, String refreshAction) {
        var t = ctx.t;
        String key = refreshAction.substring(refreshAction.indexOf(':') + 1);
        boolean saved = users.favorites(ctx.user).stream().anyMatch(f -> f.camera().equals(c.id()));
        var view = new ArrayList<Button>();
        view.add(Button.of(t.get("btn.refresh"), refreshAction));
        if (zoneCameras > 1) {
            view.add(Button.of(t.get("btn.accidentCameras", zoneCameras), "aco:" + key));
        }
        return new Keyboard().add(view)
                .row(t.get(saved ? "btn.saved" : "btn.save"), "acs:" + key, t.get("btn.cameraDetails"), "cam:" + c.id())
                .add(backRow(ctx, ctx.s.accidentBack));
    }

    /**
     * Álbum con las cámaras de la zona de un accidente (como mucho {@link #ZONE_CAMERAS}, de la más próxima a
     * la más lejana), para ver hasta dónde llega la retención.
     *
     * @param ctx contexto de la acción
     * @param key clave del accidente ({@link #key})
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void zoneAlbum(Ctx ctx, String key) throws Exception {
        Optional<Incident> found = find(key);
        if (found.isEmpty()) {
            gone(ctx);
            return;
        }
        ctx.ackNow("");
        var cameras = camerasFor(found.get(), feeds.cameras(), ZONE_CAMERAS_KM);
        ctx.s.albumBack = ctx.s.accidentBack;
        screens.cameras.album(ctx, cameras.subList(0, Math.min(ZONE_CAMERAS, cameras.size())), "aco:" + key);
    }

    /**
     * Guarda en favoritos la cámara que se muestra con un accidente y marca el botón como guardado.
     *
     * @param ctx contexto de la acción
     * @param key clave del accidente ({@link #key})
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void save(Ctx ctx, String key) throws Exception {
        Optional<Incident> found = find(key);
        if (found.isEmpty()) {
            gone(ctx);
            return;
        }
        var cameras = camerasFor(found.get(), feeds.cameras(), ZONE_CAMERAS_KM);
        if (cameras.isEmpty()) {
            open(ctx, key, false);
            return;
        }
        Camera c = cameras.getFirst();
        if (screens.cameras.saveFavorite(ctx, c)) {
            boolean far = distanceKm(found.get(), c) > CLOSE_CAMERA_KM;
            screens.cameras.replaceKeyboard(ctx, photoKeyboard(ctx, c, cameras.size(), (far ? "acv:" : "ac:") + key));
        }
    }

    /**
     * El accidente ya no está en el parte (se ha resuelto o ha cambiado): se avisa y se vuelve a elegir zona.
     *
     * @param ctx contexto de la acción
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void gone(Ctx ctx) throws Exception {
        ctx.toast = ctx.t.get("toast.accidentGone");
        zones(ctx);
    }

    // ================================================================ Datos

    /**
     * Accidentes vigentes de todas las fuentes ({@link Incident#accident}: también los que han obligado a
     * cortar la carretera), del más reciente al más antiguo; los que no indican desde cuándo van al final.
     * A igualdad, por carretera y PK.
     *
     * @return los accidentes
     */
    List<Incident> accidents() {
        return feeds.incidents().stream().filter(Incident::accident)
                .sorted(Comparator.comparing(Incident::start, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(Incident::road, Roads.NATURAL).thenComparingDouble(Incident::lowPk))
                .toList();
    }

    /**
     * Accidentes que afectan a los favoritos del usuario, con el mismo criterio que los avisos y la lista de
     * incidencias en favoritos ({@link BotController#affects}).
     *
     * @param ctx contexto de la acción
     * @param accidents accidentes entre los que se busca
     * @return los que afectan a algún favorito, en el mismo orden
     */
    private List<Incident> inFavorites(Ctx ctx, List<Incident> accidents) {
        var favorites = users.favorites(ctx.user);
        if (favorites.isEmpty()) {
            return List.of();
        }
        var cameras = feeds.cameras();
        return accidents.stream()
                .filter(i -> BotController.affectsAny(favorites, i, cameras)).toList();
    }

    /**
     * Accidente vigente con la clave indicada.
     *
     * @param key clave del accidente ({@link #key})
     * @return el accidente, o vacío si ya no está en el parte
     */
    private Optional<Incident> find(String key) {
        return feeds.incidents().stream().filter(i -> i.accident() && key(i).equals(key))
                .findFirst();
    }

    /**
     * Clave corta de un accidente para los botones: el {@link String#hashCode()} de su identificador en
     * hexadecimal, de hasta 8 caracteres.
     * Es estable mientras la fuente mantenga el identificador y deja sitio en los 64 bytes de cada botón.
     * Dos identificadores distintos podrían dar la misma clave, pero entre las pocas decenas de accidentes
     * vigentes la probabilidad es de una entre millones; en ese caso se abriría el primero de los dos.
     *
     * @param i accidente
     * @return la clave
     */
    static String key(Incident i) {
        return Integer.toHexString(i.id().hashCode());
    }

    /**
     * Cámaras próximas a un accidente, de la más cercana a la más lejana ({@link #distanceKm}), a
     * {@code maxKm} o menos.
     * Por orden de preferencia, se devuelve el primer grupo que no esté vacío:
     * <ol>
     * <li>las de su carretera en el sentido afectado (todas si el sentido no se conoce o son ambos; las
     * cámaras sin sentido publicado valen para cualquiera, véase {@link Direction#matches});</li>
     *   <li>las de su carretera en el otro sentido, que suelen enfocar también la calzada del accidente;</li>
     * <li>las de cualquier vía alrededor de su posición (accidentes urbanos o en carreteras sin
     * cámaras).</li>
     * </ol>
     *
     * @param i accidente
     * @param catalog catálogo de cámaras
     * @param maxKm distancia máxima
     * @return las cámaras
     */
    static List<Camera> camerasFor(Incident i, CameraCatalog catalog, double maxKm) {
        Direction direction = i.direction() == Direction.UP || i.direction() == Direction.DOWN
                ? i.direction() : Direction.BOTH;
        Comparator<Camera> nearest = Comparator.comparingDouble(c -> distanceKm(i, c));
        List<Camera> sameRoad = i.road().isBlank() ? List.of() : catalog.road(i.road()).stream()
                .filter(c -> distanceKm(i, c) <= maxKm).sorted(nearest).toList();
        List<Camera> sameDirection = sameRoad.stream().filter(c -> c.direction().matches(direction)).toList();
        if (!sameDirection.isEmpty()) {
            return sameDirection;
        }
        // El otro sentido de la misma carretera suele mostrar también la calzada del accidente: mejor que
        // otra vía.
        if (!sameRoad.isEmpty() || i.point() == null) {
            return sameRoad;
        }
        return catalog.near(i.point(), maxKm, Direction.BOTH).stream()
                .filter(c -> distanceKm(i, c) <= maxKm).sorted(nearest).toList();
    }

    /**
     * Distancia de una cámara a un accidente: por PK si los dos están en la misma carretera y lo tienen (0
     * dentro del tramo afectado; es la distancia que se recorre por la carretera) y, si no, en línea recta
     * hasta el tramo ({@link Incident#distanceKm}).
     *
     * @param i accidente
     * @param c cámara
     * @return la distancia en kilómetros, o infinito si no se puede calcular
     */
    static double distanceKm(Incident i, Camera c) {
        if (c.hasPk() && Double.isFinite(i.fromPk()) && Roads.key(c.road()).equals(Roads.key(i.road()))) {
            double pk = c.pk();
            return pk < i.lowPk() ? i.lowPk() - pk : pk > i.highPk() ? pk - i.highPk() : 0;
        }
        return c.point() == null ? Double.POSITIVE_INFINITY : i.distanceKm(c.point());
    }

}
