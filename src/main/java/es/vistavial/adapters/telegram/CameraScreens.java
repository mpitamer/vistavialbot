/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.adapters.telegram.Keyboard.Button;
import es.vistavial.adapters.telegram.Messenger.AlbumItem;
import es.vistavial.adapters.telegram.Messenger.Typing;
import es.vistavial.domain.Camera;
import es.vistavial.domain.Direction;
import es.vistavial.domain.Region;
import es.vistavial.domain.Roads;
import es.vistavial.ports.ImageProvider.Snapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Cámaras: elección por tipo de vía, carretera, tramo de 50 km, sentido o PK; la ficha de cada cámara con su
 * imagen y sus botones; y los álbumes de hasta 10 cámaras.
 */
final class CameraScreens extends ScreenGroup {

    /** Registro de las imágenes que no se pudieron descargar. */
    private static final Logger log = LoggerFactory.getLogger(CameraScreens.class);

    /** Radio de las incidencias que se muestran con una cámara. */
    static final double CAMERA_INCIDENT_RADIUS_KM = 5;
    /** Longitud, en km, de los tramos en que se divide una carretera. */
    private static final int RANGE_SIZE = 50;
    /**
     * Descargas de imágenes simultáneas de un mismo álbum.
     * Con 5, un álbum de 10 cámaras se descarga en dos tandas: casi todo el beneficio del paralelismo sin
     * lanzar de golpe 10 peticiones por álbum cuando se entregan muchas alertas a la vez (como mucho 16
     * entregas simultáneas × 5 = 80 peticiones).
     */
    static final int PARALLEL_IMAGE_DOWNLOADS = 5;

    /**
     * Crea el grupo de pantallas sobre los servicios compartidos del bot.
     *
     * @param screens servicios compartidos y demás grupos de pantallas
     */
    CameraScreens(Screens screens) {
        super(screens);
        on("types", (ctx, a) -> roadGroups(ctx));
        on("grp", (ctx, a) -> roads(ctx, Roads.Group.valueOf(a[1]), Integer.parseInt(a[2])));
        on("road", (ctx, a) -> roadRanges(ctx, a[1], a.length > 2 ? Integer.parseInt(a[2]) : 0));
        on("rng", (ctx, a) -> rangeDirections(ctx, a[1], Integer.parseInt(a[2])));
        on("rnp", (ctx, a) -> roadWithoutPk(ctx, a[1], a.length > 2 ? Integer.parseInt(a[2]) : 0));
        on("rl", (ctx, a) -> rangeList(ctx, a[1], Integer.parseInt(a[2]), Direction.valueOf(a[3]),
                Integer.parseInt(a[4])));
        on("pk", (ctx, a) -> pkList(ctx, a[1], Double.parseDouble(a[2]), Direction.valueOf(a[3]),
                Integer.parseInt(a[4])));
        on("segfav", (ctx, a) -> saveSegment(ctx, a[1], Integer.parseInt(a[2])));
        // Desde la propia foto, «cam» es el botón «Actualizar»; desde una lista, abre la cámara con la imagen
        // en caché.
        onCamera("cam", (ctx, c) -> showCamera(ctx, c, ctx.target.photo()));
        onCamera("nx", (ctx, c) -> step(ctx, c, 1));
        onCamera("pv", (ctx, c) -> step(ctx, c, -1));
        onCamera("op", this::opposite);
        onCamera("map", this::map);
        onCamera("fav+", (ctx, c) -> {
            if (saveFavorite(ctx, c)) {
                replaceKeyboard(ctx, cameraKeyboard(ctx, c));
            }
        });
        onCamera("inc5", this::incidentsAround);
        on("album", (ctx, a) -> {
            if (a.length > 2 && !a[2].equals(String.valueOf(ctx.s.albumSeq))) {
                // Botón de un álbum anterior: su lista ya no está disponible.
                ctx.toast = ctx.t.get("toast.staleList");
                return;
            }
            ctx.ackNow("");
            album(ctx, ctx.s.album, "album", a.length > 1 ? Integer.parseInt(a[1]) : 0);
        });
    }

    // ================================================================ Cámaras por carretera

    /**
     * Primer paso de «Cámaras»: tipos de vía.
     *
     * @param ctx contexto de la acción
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void roadGroups(Ctx ctx) throws Exception {
        if (!catalogReady(ctx)) {
            return;
        }
        var t = ctx.t;
        var keyboard = new Keyboard();
        for (Roads.Group group : Roads.Group.values()) {
            long count = feeds.cameras().roadNames().stream().filter(r -> Roads.group(r) == group).count();
            keyboard.row(t.get("group." + group.name()) + " (" + count + ")", "grp:" + group.name() + ":0");
        }
        out.text(ctx.target, t.get("cameras.groups", t.integer(feeds.cameras().size())), keyboard.add(
                backRow(ctx, "menu")));
    }

    /**
     * Carreteras de un tipo de vía, con el número de cámaras de cada una.
     *
     * @param ctx contexto de la acción
     * @param group tipo de vía
     * @param page página, desde 0
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void roads(Ctx ctx, Roads.Group group, int page) throws Exception {
        var catalog = feeds.cameras();
        var names = catalog.roadNames().stream().filter(r -> Roads.group(r) == group).toList();
        var buttons = page(names, page, 15).stream()
                .map(r -> Button.of(r + " (" + catalog.road(r).size() + ")", "road:" + Roads.key(r)))
                .toList();
        var keyboard = new Keyboard().grid(buttons, 3);
        pager(ctx, keyboard, "grp:" + group.name() + ":", page, names.size(), 15);
        keyboard.add(backRow(ctx, "types"));
        out.text(ctx.target, ctx.t.get("cameras.roads", ctx.t.get("group." + group.name()), names.size()), keyboard);
    }

    /**
     * Tramos de 50 km de una carretera; véase {@link #roadRanges(Ctx, String, int)}.
     *
     * @param ctx contexto de la acción
     * @param roadKey clave de la carretera en el catálogo
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void roadRanges(Ctx ctx, String roadKey) throws Exception {
        roadRanges(ctx, roadKey, 0);
    }

    /**
     * Tramos de 50 km de una carretera con su número de cámaras; deja pendiente la pregunta «escribe un PK».
     * Las carreteras sin PK (cámaras urbanas) muestran la lista de cámaras paginada.
     *
     * @param ctx contexto de la acción
     * @param roadKey clave de la carretera en el catálogo
     * @param page página, desde 0
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void roadRanges(Ctx ctx, String roadKey, int page) throws Exception {
        var t = ctx.t;
        var cameras = feeds.cameras().road(roadKey);
        if (cameras.isEmpty()) {
            out.text(ctx.target, t.get("road.unknown", Views.html(roadKey)), back(ctx, "types"));
            return;
        }
        String name = cameras.getFirst().road();
        if (cameras.stream().noneMatch(Camera::hasPk)) {
            // Cámaras urbanas sin punto kilométrico: lista directa, paginada.
            chooseCamera(ctx, cameras, "road:" + roadKey + ":", page, "grp:" + Roads.group(name).name() + ":0",
                    t.get("cameras.list", Views.html(name), cameras.size()));
            return;
        }
        ctx.s.prompt = "pk";
        ctx.s.promptArg = roadKey;
        var counts = new TreeMap<Integer, Integer>();
        cameras.stream().filter(Camera::hasPk)
                .forEach(c -> counts.merge((int) Math.floor(c.pk() / RANGE_SIZE) * RANGE_SIZE, 1, Integer::sum));
        var buttons = counts.entrySet().stream()
                .map(e -> Button.of(t.get("range.button", e.getKey(), e.getKey() + RANGE_SIZE, e.getValue()),
                        "rng:" + roadKey + ":" + e.getKey()))
                .toList();
        var keyboard = new Keyboard().grid(buttons, 2);
        long withoutPk = cameras.stream().filter(c -> !c.hasPk()).count();
        if (withoutPk > 0) {
            // Si no, las cámaras sin PK de una carretera que también tiene otras con PK no se podrían elegir.
            keyboard.row(t.get("range.noPk", withoutPk), "rnp:" + roadKey + ":0");
        }
        keyboard.add(backRow(ctx, "grp:" + Roads.group(name).name() + ":0"));
        out.text(ctx.target, t.get("road.ranges", Views.html(name), cameras.size()), keyboard);
    }

    /**
     * Cámaras sin punto kilométrico de una carretera que también tiene otras con PK, en una lista paginada.
     *
     * @param ctx contexto de la acción
     * @param roadKey clave de la carretera en el catálogo
     * @param page página, desde 0
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void roadWithoutPk(Ctx ctx, String roadKey, int page) throws Exception {
        var cameras = feeds.cameras().road(roadKey).stream().filter(c -> !c.hasPk()).toList();
        if (cameras.isEmpty()) {
            roadRanges(ctx, roadKey, 0);
            return;
        }
        chooseCamera(ctx, cameras, "rnp:" + roadKey + ":", page, "road:" + roadKey,
                ctx.t.get("cameras.noPk", Views.html(cameras.getFirst().road()), cameras.size()));
    }

    /**
     * Elección del sentido dentro de un tramo, o la lista directa si la fuente no publica sentidos.
     *
     * @param ctx contexto de la acción
     * @param roadKey clave de la carretera en el catálogo
     * @param lo PK inicial del tramo
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void rangeDirections(Ctx ctx, String roadKey, int lo) throws Exception {
        var t = ctx.t;
        var catalog = feeds.cameras();
        var all = catalog.range(roadKey, lo, lo + RANGE_SIZE, Direction.BOTH);
        if (all.isEmpty()) {
            roadRanges(ctx, roadKey);
            return;
        }
        if (all.stream().noneMatch(c -> c.direction() == Direction.UP || c.direction() == Direction.DOWN)) {
            // La fuente no publica el sentido (p. ej. cámaras de Cataluña): preguntar por él no aportaría
            // nada.
            rangeList(ctx, roadKey, lo, Direction.BOTH, 0);
            return;
        }
        String name = all.getFirst().road();
        var keyboard = new Keyboard();
        for (Direction d : List.of(Direction.UP, Direction.DOWN)) {
            int n = catalog.range(roadKey, lo, lo + RANGE_SIZE, d).size();
            if (n > 0) {
                keyboard.row(ctx.v.direction(d) + " (" + n + ")", "rl:" + roadKey + ":" + lo + ":" + d.name() + ":0");
            }
        }
        keyboard.row(ctx.v.direction(Direction.BOTH) + " (" + all.size() + ")",
                "rl:" + roadKey + ":" + lo + ":BOTH:0");
        keyboard.row(t.get("btn.saveSegment"), "segfav:" + roadKey + ":" + lo);
        keyboard.add(backRow(ctx, "road:" + roadKey));
        out.text(ctx.target, t.get("range.directions", Views.html(name), lo, lo + RANGE_SIZE), keyboard);
    }

    /**
     * Cámaras de un tramo en el sentido elegido.
     *
     * @param ctx contexto de la acción
     * @param roadKey clave de la carretera en el catálogo
     * @param lo PK inicial del tramo
     * @param d sentido elegido
     * @param page página, desde 0
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void rangeList(Ctx ctx, String roadKey, int lo, Direction d, int page) throws Exception {
        var list = feeds.cameras().range(roadKey, lo, lo + RANGE_SIZE, d);
        if (list.isEmpty()) {
            rangeDirections(ctx, roadKey, lo);
            return;
        }
        String title = ctx.t.get("range.list", Views.html(list.getFirst().road()), lo, lo + RANGE_SIZE,
                ctx.v.direction(d), list.size());
        // Si no hubo pregunta de sentido (fuente sin sentidos), «Atrás» vuelve a los tramos para no entrar en
        // bucle.
        boolean directions = list.stream()
                .anyMatch(c -> c.direction() == Direction.UP || c.direction() == Direction.DOWN);
        String back = directions ? "rng:" + roadKey + ":" + lo : "road:" + roadKey;
        chooseCamera(ctx, list, "rl:" + roadKey + ":" + lo + ":" + d.name() + ":", page, back,
                title);
    }

    /**
     * Busca la cámara más próxima a un PK.
     * Si no hay en el sentido preferido, busca en ambos; si hay cámara en ambos sentidos del mismo punto,
     * deja elegir.
     *
     * @param ctx contexto de la acción
     * @param roadKey clave de la carretera en el catálogo
     * @param pk punto kilométrico buscado
     * @param requested sentido indicado por el usuario, o {@code null} para usar su sentido preferido
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void searchPk(Ctx ctx, String roadKey, double pk, Direction requested) throws Exception {
        if (!catalogReady(ctx)) {
            return;
        }
        var t = ctx.t;
        var catalog = feeds.cameras();
        if (!catalog.hasRoad(roadKey)) {
            out.text(ctx.target, t.get("road.unknown", Views.html(roadKey)), back(ctx, "types"));
            return;
        }
        Direction direction = requested != null ? requested : ctx.prefs.direction();
        var found = catalog.closestByPk(roadKey, pk, direction);
        if (found.isEmpty() && direction != Direction.BOTH) {
            direction = Direction.BOTH;
            found = catalog.closestByPk(roadKey, pk, direction);
        }
        if (found.isEmpty()) {
            roadRanges(ctx, roadKey);
        } else {
            showClosest(ctx, roadKey, pk, requested == null && direction == Direction.BOTH, direction, found);
        }
    }

    /**
     * Muestra las cámaras más próximas a un PK: la única que hay, una lista si hay varias empatadas o, si
     * puede elegir sentido y hay otra cámara en el mismo punto del sentido contrario, las dos.
     * Si la más próxima está a más de 500 m del PK pedido, se avisa.
     *
     * @param ctx contexto de la acción
     * @param roadKey clave de la carretera
     * @param pk punto kilométrico buscado
     * @param anyDirection el usuario no pidió sentido y se busca en ambos
     * @param direction sentido de la búsqueda
     * @param found cámaras empatadas en el PK más próximo, al menos una
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void showClosest(Ctx ctx, String roadKey, double pk, boolean anyDirection, Direction direction,
            List<Camera> found) throws Exception {
        var t = ctx.t;
        double distance = Math.abs(found.getFirst().pk() - pk);
        if (distance > 0.5) {
            ctx.toast = t.get("toast.closestPk", t.pk(found.getFirst().pk()));
        }
        if (found.size() == 1 && anyDirection) {
            // Si hay cámara del otro sentido en el mismo punto, se ofrece elegir.
            Camera only = found.getFirst();
            var pair = feeds.cameras().opposite(only).filter(o -> Math.abs(o.pk() - only.pk()) < 0.5);
            if (pair.isPresent()) {
                pkList(ctx, roadKey, pk, Direction.BOTH, 0, List.of(only, pair.get()));
                return;
            }
        }
        if (found.size() == 1) {
            if (distance > 0.5) {
                ctx.note = t.get("search.closest", t.pk(pk));
            }
            showCamera(ctx, found.getFirst());
            return;
        }
        pkList(ctx, roadKey, pk, direction, 0, found);
    }

    /**
     * Cámaras empatadas en el PK más próximo (para la paginación).
     *
     * @param ctx contexto de la acción
     * @param roadKey clave de la carretera en el catálogo
     * @param pk punto kilométrico buscado
     * @param d sentido
     * @param page página, desde 0
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void pkList(Ctx ctx, String roadKey, double pk, Direction d, int page) throws Exception {
        pkList(ctx, roadKey, pk, d, page, feeds.cameras().closestByPk(roadKey, pk, d));
    }

    /**
     * Lista de cámaras de un mismo PK entre las que elegir.
     *
     * @param ctx contexto de la acción
     * @param roadKey clave de la carretera en el catálogo
     * @param pk punto kilométrico buscado
     * @param d sentido
     * @param page página, desde 0
     * @param list cámaras empatadas
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void pkList(Ctx ctx, String roadKey, double pk, Direction d, int page, List<Camera> list) throws Exception {
        if (list.isEmpty()) {
            roadRanges(ctx, roadKey);
            return;
        }
        String title = ctx.t.get("search.choose", Views.html(list.getFirst().road()), ctx.t.pk(pk));
        String key = String.valueOf(pk);
        chooseCamera(ctx, list, "pk:" + roadKey + ":" + key + ":" + d.name() + ":", page, "road:" + roadKey, title);
    }

    /**
     * Lista paginada de cámaras con el botón de álbum; con una sola cámara, la muestra directamente.
     *
     * @param ctx contexto de la acción
     * @param list cámaras
     * @param pagePrefix acción de las páginas (también es el destino de «Atrás» tras el álbum)
     * @param page página, desde 0
     * @param backAction destino de «Atrás»
     * @param title      texto del mensaje
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void chooseCamera(Ctx ctx, List<Camera> list, String pagePrefix, int page, String backAction, String title)
            throws Exception {
        if (list.size() == 1) {
            showCamera(ctx, list.getFirst());
            return;
        }
        ctx.s.albumBack = pagePrefix + page;
        var keyboard = new Keyboard();
        for (Camera c : page(list, page, 8)) {
            keyboard.row(Views.shorten(ctx.v.cameraButton(c), 60), "cam:" + c.id());
        }
        pager(ctx, keyboard, pagePrefix, page, list.size(), 8);
        keyboard.row(ctx.t.get("btn.album", Math.min(list.size(), 10)), albumAction(ctx, list, 0));
        keyboard.add(backRow(ctx, backAction));
        out.text(ctx.target, title, keyboard);
    }

    // ================================================================ Ficha de cámara

    /**
     * Teclado de una cámara: PK anterior y siguiente, imagen (actualizar, otro sentido), herramientas (mapa,
     * incidencias) y navegación general.
     * Como mucho dos botones de texto largo por fila, para que ninguno se recorte en un móvil, y solo los
     * botones que llevan a algún sitio.
     *
     * @param ctx contexto de la acción
     * @param c cámara
     * @return el teclado
     */
    Keyboard cameraKeyboard(Ctx ctx, Camera c) {
        var t = ctx.t;
        var catalog = feeds.cameras();
        boolean saved = users.favorites(ctx.user).stream().anyMatch(f -> f.camera().equals(c.id()));
        var navigation = new ArrayList<Button>();
        catalog.step(c, -1).ifPresent(p -> navigation.add(Button.of(t.get("btn.prevPk", t.pk(p.pk())), "pv:" + c.id())));
        catalog.step(c, 1).ifPresent(n -> navigation.add(Button.of(t.get("btn.nextPk", t.pk(n.pk())), "nx:" + c.id())));
        var view = new ArrayList<Button>();
        view.add(Button.of(t.get("btn.refresh"), "cam:" + c.id()));
        if (catalog.opposite(c).isPresent()) {
            view.add(Button.of(t.get("btn.opposite"), "op:" + c.id()));
        }
        var tools = new ArrayList<Button>();
        tools.add(Button.of(t.get("btn.map"), "map:" + c.id()));
        tools.add(Button.of(t.get("btn.cameraIncidents"), "inc5:" + c.id()));
        String back = c.hasPk() && catalog.hasRoad(c.road())
                ? "rng:" + Roads.key(c.road()) + ":" + (int) Math.floor(c.pk() / RANGE_SIZE) * RANGE_SIZE
                : "types";
        return new Keyboard().add(navigation).add(view).add(tools)
                .row(t.get(saved ? "btn.saved" : "btn.save"), "fav+:" + c.id(),
                        t.get("btn.cameraToGroup"), "cg:" + c.id())
                .row(t.get("btn.back"), back, t.get("btn.home"), "menu");
    }

    /**
     * Pie de foto de una cámara con las incidencias que la afectan (a menos de 5 km de su tramo o en su mismo
     * tramo de PK) y la nota pendiente del contexto.
     *
     * @param ctx contexto de la acción
     * @param c cámara
     * @param snapshot imagen con su hora de captura
     * @return el pie de foto en HTML de Telegram
     */
    String caption(Ctx ctx, Camera c, Snapshot snapshot) {
        var near = feeds.incidentsAround(c, CAMERA_INCIDENT_RADIUS_KM);
        String caption = ctx.v.caption(c, snapshot.capturedAt(), snapshot.fallback(), near,
                feeds.incidentsUpdated(Region.of(c.point()).orElse(null)), ctx.passenger());
        return ctx.note.isEmpty() ? caption : ctx.note + "\n" + caption;
    }

    /**
     * Muestra una cámara usando la imagen en caché.
     *
     * @param ctx contexto de la acción
     * @param c cámara
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void showCamera(Ctx ctx, Camera c) throws Exception {
        showCamera(ctx, c, false);
    }

    /**
     * Muestra una cámara con su pie de foto y su teclado; si el usuario se desplaza y no ha confirmado que
     * viaja como acompañante, primero se lo pregunta.
     *
     * @param ctx contexto de la acción
     * @param c cámara
     * @param refresh el usuario pulsó «Actualizar»: se pregunta al servidor si hay una imagen más reciente
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void showCamera(Ctx ctx, Camera c, boolean refresh) throws Exception {
        if (ctx.needsConsent()) {
            screens.menu.askPassenger(ctx, "cam:" + c.id());
            return;
        }
        Snapshot snapshot;
        try {
            snapshot = download(ctx, c, refresh);
        } catch (InterruptedException e) {
            throw e; // Cierre del bot: no es que la imagen no esté disponible.
        } catch (Exception e) {
            log.debug("Imagen no disponible ({}): {}", c.id(), e.toString());
            var keyboard = new Keyboard().row(ctx.t.get("btn.retry"), "cam:" + c.id());
            feeds.cameras().near(c.point(), 15, Direction.BOTH).stream()
                    .filter(o -> !o.id().equals(c.id())).findFirst()
                    .ifPresent(o -> keyboard.row(ctx.t.get("btn.nearbyCamera", ctx.v.cameraButton(o)), "cam:" + o.id()));
            String back = c.hasPk() && feeds.cameras().hasRoad(c.road())
                    ? "rng:" + Roads.key(c.road()) + ":" + (int) Math.floor(c.pk() / RANGE_SIZE) * RANGE_SIZE
                    : "types";
            keyboard.add(backRow(ctx, back));
            out.text(ctx.target.photo() ? ctx.target.asNew() : ctx.target,
                    ctx.t.get("camera.unavailable", ctx.v.cameraTitle(c)), keyboard);
            return;
        }
        if (ctx.needsConsent()) {
            // Empezó a desplazarse mientras se descargaba la imagen.
            screens.menu.askPassenger(ctx, "cam:" + c.id());
            return;
        }
        out.photo(ctx.target, snapshot.jpeg(), caption(ctx, c, snapshot), cameraKeyboard(ctx, c));
    }

    /**
     * Obtiene la imagen de una cámara para enviarla como foto.
     * Si está en caché la respuesta es inmediata y el indicador «enviando foto…» sobra; si no, el indicador
     * viaja mientras se descarga y este método no vuelve hasta que Telegram lo ha recibido, para que nunca
     * llegue después de la foto (ni de un mensaje de error).
     *
     * @param ctx contexto de la acción
     * @param c cámara
     * @param refresh se pregunta al servidor si hay una imagen más reciente aunque la de la caché sea
     * reciente
     * @return la imagen
     * @throws Exception si la imagen no está disponible o se interrumpe la espera
     */
    Snapshot download(Ctx ctx, Camera c, boolean refresh) throws Exception {
        var typing = !refresh && images.isFresh(c) ? Typing.NONE : out.typingWhile(ctx.target.chatId(), "upload_photo");
        try {
            return images.image(c, refresh);
        } finally {
            typing.await();
        }
    }

    /** Lo que hace un botón con la cámara que indica. */
    @FunctionalInterface
    private interface CameraHandler {
        /**
         * Atiende el botón.
         *
         * @param ctx contexto de la acción
         * @param c la cámara del botón
         * @throws Exception si Telegram rechaza el envío o falla la red
         */
        void handle(Ctx ctx, Camera c) throws Exception;
    }

    /**
     * Registra un botón {@code prefijo:idCámara}.
     * Si la cámara ya no está en el catálogo, se avisa y se vuelve a los tipos de vía.
     *
     * @param prefix prefijo de la acción
     * @param handler lo que hace con la cámara
     */
    private void onCamera(String prefix, CameraHandler handler) {
        on(prefix, (ctx, a) -> {
            Optional<Camera> found = feeds.cameras().get(a[1]);
            if (found.isPresent()) {
                handler.handle(ctx, found.get());
            } else {
                ctx.toast = ctx.t.get("toast.cameraGone");
                roadGroups(ctx);
            }
        });
    }

    /**
     * Cámara siguiente o anterior de la misma carretera y sentido.
     *
     * @param ctx contexto de la acción
     * @param c cámara actual
     * @param step 1 para la siguiente, -1 para la anterior
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void step(Ctx ctx, Camera c, int step) throws Exception {
        var next = feeds.cameras().step(c, step);
        if (next.isPresent()) {
            showCamera(ctx, next.get());
        } else {
            ctx.toast = ctx.t.get(step > 0 ? "toast.lastCamera" : "toast.firstCamera");
        }
    }

    /**
     * Cámara del mismo punto en el sentido contrario.
     *
     * @param ctx contexto de la acción
     * @param c cámara actual
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void opposite(Ctx ctx, Camera c) throws Exception {
        var opposite = feeds.cameras().opposite(c);
        if (opposite.isPresent()) {
            showCamera(ctx, opposite.get());
        } else {
            ctx.toast = ctx.t.get("toast.noOpposite");
        }
    }

    /**
     * Ubicación de la cámara en el mapa, con botones para volver a ella o al menú.
     *
     * @param ctx contexto de la acción
     * @param c cámara
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void map(Ctx ctx, Camera c) throws Exception {
        out.api().call("sendVenue", Map.of("chat_id", ctx.target.chatId(),
                "latitude", c.point().lat(), "longitude", c.point().lon(),
                "title", ctx.v.cameraButton(c),
                "address", venueAddress(ctx, c),
                "reply_markup", new Keyboard().row(ctx.t.get("btn.backToCamera"), "cam:" + c.id(),
                        ctx.t.get("btn.home"), "menu").markup(plainFilter(ctx))));
    }

    /**
     * Incidencias cerca de la cámara, en un mensaje nuevo que vuelve a ella.
     *
     * @param ctx contexto de la acción
     * @param c cámara
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void incidentsAround(Ctx ctx, Camera c) throws Exception {
        ctx.s.location = c.point();
        ctx.s.locationName = null;
        ctx.s.nearBack = "cam:" + c.id();
        screens.incidents.incidents(new Ctx(screens, ctx.user, ctx.target.asNew(), ctx.prefs, null), "n", "", 0);
    }

    /**
     * Guarda una cámara en los favoritos del usuario, si no estaba ya, y prepara el aviso breve que lo
     * confirma.
     *
     * @param ctx contexto de la acción
     * @param c cámara
     * @return {@code true} si se ha guardado; {@code false} si ya estaba en sus favoritos o no caben más
     */
    boolean saveFavorite(Ctx ctx, Camera c) {
        var favorites = users.favorites(ctx.user);
        boolean exists = favorites.stream().anyMatch(f -> f.camera().equals(c.id()));
        if (exists || favorites.size() >= MAX_FAVORITES) {
            ctx.toast = exists ? ctx.t.get("toast.alreadySaved") : ctx.t.get("toast.favoritesFull", MAX_FAVORITES);
            return false;
        }
        users.addFavorite(ctx.user, Messenger.stripEmoji(ctx.v.cameraButton(c)), c.id(),
                Roads.key(c.road()), c.hasPk() ? c.pk() : 0, c.hasPk() ? c.pk() : 0);
        ctx.toast = ctx.t.get("toast.saved");
        return true;
    }

    /**
     * Cambia los botones del mensaje pulsado sin tocar su foto ni su texto (por ejemplo, «Guardada en
     * favoritos» tras guardar la cámara).
     *
     * @param ctx contexto de la acción
     * @param keyboard botones nuevos
     * @throws Exception si falla la red
     */
    void replaceKeyboard(Ctx ctx, Keyboard keyboard) throws Exception {
        try {
            out.api().call("editMessageReplyMarkup", Map.of("chat_id", ctx.target.chatId(),
                    "message_id", ctx.target.messageId(), "reply_markup", keyboard.markup(plainFilter(ctx))));
        } catch (TelegramClient.TelegramException ignored) {
            // Los botones se actualizarán la próxima vez que se abra la pantalla.
        }
    }

    /**
     * Texto de la «dirección» del mapa de una cámara: sentido y provincia, sin emojis ni HTML.
     *
     * @param ctx contexto de la acción
     * @param c cámara
     * @return el texto
     */
    static String venueAddress(Ctx ctx, Camera c) {
        String address = Messenger.stripEmoji(ctx.v.cameraDirection(c) + " · " + Roads.titleCase(c.province()))
                .replaceAll("<[^>]+>", "").replaceAll("^\\s*·\\s*|\\s*·\\s*$", "").strip();
        return address.isEmpty() ? c.source() : address;
    }

    /**
     * Guarda la lista de cámaras de la pantalla actual para el botón de álbum y devuelve la acción de ese
     * botón, con la versión de la lista.
     * Si la lista no ha cambiado, conserva la versión (los botones ya enviados siguen valiendo).
     *
     * @param ctx contexto de la acción
     * @param cameras cámaras de la pantalla
     * @param offset primera cámara del álbum
     * @return la acción del botón de álbum
     */
    String albumAction(Ctx ctx, List<Camera> cameras, int offset) {
        if (!cameras.equals(ctx.s.album)) {
            ctx.s.album = cameras;
            ctx.s.albumSeq++;
        }
        return "album:" + offset + ":" + ctx.s.albumSeq;
    }

    /**
     * Envía hasta 10 cámaras como álbum.
     * Telegram no admite botones en los álbumes, así que después se envía un mensaje breve con «Atrás» y
     * «Menú» para no obligar a volver a mensajes anteriores.
     *
     * @param ctx contexto de la acción
     * @param cameras cámaras
     * @param pendingAction acción que se repite si hay que confirmar antes el modo acompañante
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void album(Ctx ctx, List<Camera> cameras, String pendingAction) throws Exception {
        album(ctx, cameras, pendingAction, 0);
    }

    /**
     * Envía las cámaras {@code offset … offset + 9} de la lista como álbum (Telegram admite 10 fotos por
     * álbum).
     * Si quedan más, el mensaje de navegación ofrece «Siguientes», que envía el bloque siguiente.
     *
     * @param ctx contexto de la acción
     * @param cameras cámaras
     * @param pendingAction acción que se repite si hay que confirmar antes el modo acompañante
     * @param offset        posición de la primera cámara de este bloque
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void album(Ctx ctx, List<Camera> cameras, String pendingAction, int offset) throws Exception {
        album(ctx, cameras, pendingAction, offset, false);
    }

    /**
     * Envía el primer bloque de un álbum como parte de una alerta programada.
     * Si las fotos llegan y falla el mensaje de navegación que va detrás, la alerta se da por entregada: al
     * reintentarla se repetirían las fotos.
     * Un 403 (el usuario bloqueó el bot) y el cierre del bot sí se propagan.
     *
     * @param ctx contexto de la acción
     * @param cameras cámaras
     * @param pendingAction acción que se repite si hay que confirmar antes el modo acompañante
     * @throws Exception si Telegram rechaza las fotos o falla la red
     */
    void deliverAlbum(Ctx ctx, List<Camera> cameras, String pendingAction) throws Exception {
        album(ctx, cameras, pendingAction, 0, true);
    }

    /**
     * Envía un bloque del álbum.
     *
     * @param ctx contexto de la acción
     * @param cameras cámaras
     * @param pendingAction acción que se repite si hay que confirmar antes el modo acompañante
     * @param offset posición de la primera cámara de este bloque
     * @param delivery es una entrega programada (véase {@link #deliverAlbum})
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void album(Ctx ctx, List<Camera> cameras, String pendingAction, int offset, boolean delivery)
            throws Exception {
        // Siempre y antes de nada: guarda el álbum en la sesión para «Siguientes» y para el reintento.
        String nextAction = albumAction(ctx, cameras, offset + 10);
        String retry = offset == 0 ? pendingAction : "album:" + offset;
        if (ctx.needsConsent()) {
            screens.menu.askPassenger(ctx, retry);
            return;
        }
        if (offset >= cameras.size()) {
            out.text(ctx.target.asNew(), ctx.t.get("album.empty"), back(ctx, ctx.s.albumBack));
            return;
        }
        int end = Math.min(cameras.size(), offset + 10);
        var block = cameras.subList(offset, end);
        var typing = block.stream().allMatch(images::isFresh) ? Typing.NONE
                : out.typingWhile(ctx.target.chatId(), "upload_photo");
        var items = albumItems(ctx, block, fetchAll(block));
        int failed = block.size() - items.size();
        typing.await();
        if (ctx.needsConsent()) {
            // Empezó a desplazarse mientras se descargaban las imágenes.
            screens.menu.askPassenger(ctx, retry);
            return;
        }
        if (!items.isEmpty()) {
            out.album(ctx.target, items);
        }
        String note = albumNote(ctx, items.size(), failed, offset, end, cameras.size());
        sendNote(ctx, note, albumNavigation(ctx, cameras, end, nextAction), delivery && !items.isEmpty());
    }

    /**
     * Botones que van detrás de un bloque del álbum: «Siguientes», si quedan cámaras, y volver.
     *
     * @param ctx contexto de la acción
     * @param cameras cámaras del álbum
     * @param end posición siguiente a la última cámara enviada
     * @param nextAction acción de «Siguientes»
     * @return los botones
     */
    private Keyboard albumNavigation(Ctx ctx, List<Camera> cameras, int end, String nextAction) {
        var navigation = new Keyboard();
        if (end < cameras.size()) {
            navigation.row(ctx.t.get("btn.albumNext", Math.min(10, cameras.size() - end)), nextAction);
        }
        navigation.add(backRow(ctx, ctx.s.albumBack));
        return navigation;
    }

    /**
     * Envía el mensaje de navegación que va detrás de las fotos de un álbum.
     *
     * @param ctx contexto de la acción
     * @param note texto del mensaje
     * @param navigation botones
     * @param photosDelivered es una alerta programada cuyas fotos ya llegaron: si falla el mensaje, la alerta
     * se da por entregada (salvo un 403 o el cierre del bot)
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void sendNote(Ctx ctx, String note, Keyboard navigation, boolean photosDelivered) throws Exception {
        try {
            out.text(ctx.target.asNew(), note, navigation);
        } catch (Exception e) {
            boolean blocked = e instanceof TelegramClient.TelegramException t && t.code() == 403;
            if (!photosDelivered || blocked || e instanceof InterruptedException) {
                throw e;
            }
            log.warn("Fotos de una alerta entregadas sin su mensaje de navegación: {}", e.toString());
        }
    }

    /**
     * Fotos del álbum con su pie, sin las cámaras cuya imagen no está disponible.
     *
     * @param ctx contexto de la acción
     * @param block cámaras de este bloque
     * @param snapshots imagen de cada cámara en el mismo orden, o {@code null} si no está disponible
     * @return las fotos que se pueden enviar
     */
    private List<AlbumItem> albumItems(Ctx ctx, List<Camera> block, List<Snapshot> snapshots) {
        var items = new ArrayList<AlbumItem>();
        for (int k = 0; k < block.size(); k++) {
            if (snapshots.get(k) != null) {
                items.add(new AlbumItem(snapshots.get(k).jpeg(), caption(ctx, block.get(k), snapshots.get(k))));
            }
        }
        return items;
    }

    /**
     * Mensaje tras un álbum: cuántas fotos se enviaron, cuántas no estaban disponibles y, si la lista no cabe
     * en un álbum, qué parte se ha enviado.
     *
     * @param ctx contexto de la acción
     * @param sent fotos enviadas
     * @param failed imágenes no disponibles
     * @param offset posición de la primera cámara del bloque
     * @param end posición siguiente a la última del bloque
     * @param total cámaras de la lista
     * @return el mensaje
     */
    private static String albumNote(Ctx ctx, int sent, int failed, int offset, int end, int total) {
        var note = new ArrayList<String>();
        note.add(ctx.t.get("album.sent", sent));
        if (failed > 0) {
            note.add(ctx.v.count(failed, "album.failed"));
        }
        if (total > 10) {
            note.add(ctx.t.get("album.range", offset + 1, end, total));
        }
        return String.join("\n", note);
    }

    /**
     * Descarga las imágenes de varias cámaras a la vez, como mucho {@link #PARALLEL_IMAGE_DOWNLOADS}
     * simultáneas.
     * Cada descarga espera sobre todo a la red (una ida y vuelta al servidor de la cámara); hacerlas a la vez
     * reduce el tiempo de un álbum de 10 cámaras de la suma de las 10 esperas a poco más que la más lenta
     * (medido con cámaras reales de la A-4: de 190–480 ms a unos 65 ms).
     *
     * @param cameras cámaras, en el orden del álbum
     * @return la imagen de cada cámara en el mismo orden, o {@code null} en las que no están disponibles
     * @throws InterruptedException si se interrumpe la espera
     */
    List<Snapshot> fetchAll(List<Camera> cameras) throws InterruptedException {
        var slots = new Semaphore(PARALLEL_IMAGE_DOWNLOADS);
        var result = new ArrayList<Snapshot>();
        try (var downloads = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = new ArrayList<Future<Snapshot>>();
            for (Camera c : cameras) {
                pending.add(downloads.submit(() -> {
                    slots.acquire();
                    try {
                        return images.image(c);
                    } finally {
                        slots.release();
                    }
                }));
            }
            for (var download : pending) {
                try {
                    result.add(download.get());
                } catch (ExecutionException e) {
                    log.debug("Imagen no disponible para el álbum: {}", e.getCause().toString());
                    result.add(null);
                }
            }
        }
        return result;
    }

    /**
     * Guarda en favoritos el tramo de 50 km que empieza en el PK {@code lo}, si tiene cámaras y caben más
     * favoritos.
     *
     * @param ctx contexto de la acción
     * @param roadKey clave de la carretera en el catálogo
     * @param lo PK inicial del tramo
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void saveSegment(Ctx ctx, String roadKey, int lo) throws Exception {
        var cameras = feeds.cameras().range(roadKey, lo, lo + RANGE_SIZE, Direction.BOTH);
        if (cameras.isEmpty()) {
            ctx.toast = ctx.t.get("toast.noSegment"); // El tramo viene en el botón: puede ser antiguo o inventado.
            return;
        }
        if (users.favorites(ctx.user).size() >= MAX_FAVORITES) {
            ctx.toast = ctx.t.get("toast.favoritesFull", MAX_FAVORITES);
            return;
        }
        String name = cameras.getFirst().road();
        users.addFavorite(ctx.user, name + " · PK " + lo + "–" + (lo + RANGE_SIZE), "", roadKey, lo, lo + RANGE_SIZE);
        ctx.toast = ctx.t.get("toast.segmentSaved");
    }

}
