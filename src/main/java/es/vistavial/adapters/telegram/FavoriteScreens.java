/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.adapters.telegram.Keyboard.Button;
import es.vistavial.domain.Camera;
import es.vistavial.domain.Direction;
import es.vistavial.domain.Roads;
import es.vistavial.ports.UserRepository.Favorite;
import es.vistavial.ports.UserRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;

/**
 * Favoritos (cámaras y tramos) y grupos de favoritos: lista, ficha, renombrar, eliminar y guardar cámaras
 * cercanas en un grupo o mover un favorito de grupo.
 */
final class FavoriteScreens extends ScreenGroup {

    /** Longitud máxima del nombre de un grupo de favoritos. */
    static final int MAX_GROUP_NAME = 30;
    /** Grupos por página al elegir el grupo de destino. */
    private static final int GROUPS_PER_PAGE = 8;

    /**
     * Crea el grupo de pantallas sobre los servicios compartidos del bot.
     *
     * @param screens servicios compartidos y demás grupos de pantallas
     */
    FavoriteScreens(Screens screens) {
        super(screens);
        // Lista de favoritos y cada favorito.
        on("favs", (ctx, a) -> favorites(ctx, Integer.parseInt(a[1])));
        on("fo", (ctx, a) -> openFavorite(ctx, Long.parseLong(a[1]),
                a.length > 2 ? Integer.parseInt(a[2]) : 0));
        on("fr", (ctx, a) -> askRename(ctx, Long.parseLong(a[1])));
        on("fe", (ctx, a) -> editFavorite(ctx, Long.parseLong(a[1])));
        on("fgd", (ctx, a) -> {
            // «Deshacer grupo» de un mensaje anterior a 1.6.0: conserva su comportamiento (no borra
            // favoritos).
            users.removeGroup(ctx.user, Long.parseLong(a[1]));
            ctx.toast = ctx.t.get("toast.ungrouped");
            favorites(ctx, 0);
        });
        on("fd", (ctx, a) -> confirmRemove(ctx, Long.parseLong(a[1])));
        on("fdy", (ctx, a) -> removeFavorite(ctx, Long.parseLong(a[1])));
        on("fall", (ctx, a) -> {
            ctx.ackNow("");
            ctx.s.albumBack = "favs:0";
            var all = users.favorites(ctx.user).stream().map(Favorite::id).toList();
            screens.cameras.album(ctx, expand(ctx.user, all), "fall");
        });
        // Grupos: elegir cámaras o un favorito, el grupo y gestionarlo.
        on("ng", (ctx, a) -> {
            if (staleNearList(ctx, a)) {
                return;
            }
            startGrouping(ctx, 0);
            groupPickCameras(ctx);
        });
        on("ngl", (ctx, a) -> groupPickCameras(ctx));
        on("ngt", (ctx, a) -> {
            if (!staleNearList(ctx, a.length > 2 ? new String[] {a[0], a[2]} : a)) {
                toggleGroupCamera(ctx, a[1]);
            }
        });
        on("ngc", (ctx, a) -> groupChoose(ctx, 0));
        on("gch", (ctx, a) -> groupChoose(ctx, Integer.parseInt(a[1])));
        on("fgm", (ctx, a) -> {
            startGrouping(ctx, Long.parseLong(a[1]));
            groupChoose(ctx, 0);
        });
        on("cg", (ctx, a) -> cameraToGroup(ctx, a[1]));
        on("gpk", (ctx, a) -> {
            // Botón de un mensaje anterior: el grupo puede haberse deshecho desde entonces.
            long id = Long.parseLong(a[1]);
            if (users.group(ctx.user, id).isPresent()) {
                applyGroup(ctx, id);
            } else {
                groupChoose(ctx, 0);
            }
        });
        on("gps", (ctx, a) -> applyGroup(ctx, users.addGroup(ctx.user, ctx.t.get("group.name." + a[1]))));
        on("gp0", (ctx, a) -> applyGroup(ctx, 0));
        on("gpt", (ctx, a) -> askGroupName(ctx, "group-new", 0));
        on("fg", (ctx, a) -> group(ctx, Long.parseLong(a[1]), a.length > 2 ? Integer.parseInt(a[2]) : 0));
        on("fga", (ctx, a) -> {
            ctx.ackNow("");
            long id = Long.parseLong(a[1]);
            ctx.s.albumBack = "fg:" + id;
            var members = groupFavorites(ctx.user, id);
            screens.cameras.album(ctx, expand(ctx.user, members), "fga:" + id);
        });
        on("fgr", (ctx, a) -> askGroupName(ctx, "group-rename", Long.parseLong(a[1])));
        on("fgx", (ctx, a) -> confirmRemoveGroup(ctx, Long.parseLong(a[1])));
        on("fgxy", (ctx, a) -> removeGroup(ctx, Long.parseLong(a[1])));
    }

    /**
     * Lista de favoritos con sus botones para abrir, renombrar y eliminar.
     *
     * @param ctx contexto de la acción
     * @param page página, desde 0
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void favorites(Ctx ctx, int page) throws Exception {
        var t = ctx.t;
        var list = users.favorites(ctx.user);
        if (list.isEmpty()) {
            out.text(ctx.target, t.get("favorites.empty"), new Keyboard()
                    .row(t.get("btn.cameras"), "types", t.get("btn.near"), "loc:favs:0")
                    .row(t.get("btn.home"), "menu"));
            return;
        }
        var keyboard = new Keyboard();
        // Primero los grupos, plegados («📁 Trabajo · 3»); después los favoritos sin grupo.
        // Todos se paginan juntos, de modo que el teclado no crece aunque haya muchos grupos.
        var entries = new ArrayList<Object>(users.groups(ctx.user));
        entries.addAll(list.stream().filter(f -> !f.grouped()).toList());
        for (Object entry : page(entries, page, 8)) {
            if (entry instanceof UserRepository.Group g) {
                keyboard.row(t.get("btn.group", Views.shorten(g.name(), MAX_GROUP_NAME), g.favorites()), "fg:" + g.id());
            } else if (entry instanceof Favorite f) {
                keyboard.row((f.isSegment() ? "🛣️ " : "📷 ") + Views.shorten(f.label(), 40), "fo:" + f.id(),
                        "✏️", "fe:" + f.id(), "🗑", "fd:" + f.id()).together();
            }
        }
        pager(ctx, keyboard, "favs:", page, entries.size(), 8);
        if (list.size() > 1) {
            keyboard.row(t.get("btn.viewAll"), "fall");
        }
        keyboard.row(t.get("btn.alerts"), "alerts", t.get("btn.home"), "menu");
        out.text(ctx.target, t.get("favorites.title", list.size()), keyboard);
    }

    /**
     * Cámaras de los favoritos indicados (los tramos se expanden en sus cámaras), sin repetir.
     *
     * @param user identificador de Telegram del usuario
     * @param ids identificadores de los favoritos
     * @return las cámaras, en el orden de los favoritos
     */
    List<Camera> expand(long user, List<Long> ids) {
        var cameras = new LinkedHashMap<String, Camera>();
        var catalog = feeds.cameras();
        for (Favorite f : users.favorites(user)) {
            if (!ids.contains(f.id())) {
                continue;
            }
            if (f.isSegment()) {
                catalog.range(f.road(), f.lo(), f.hi(), Direction.BOTH).forEach(c -> cameras.put(c.id(), c));
            } else {
                catalog.get(f.camera()).ifPresent(c -> cameras.put(c.id(), c));
            }
        }
        return List.copyOf(cameras.values());
    }

    /**
     * Abre un favorito: cámara o tramo.
     *
     * @param ctx contexto de la acción
     * @param id identificador del favorito
     * @param page página de la lista de la que se viene, para el botón «Atrás»
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void openFavorite(Ctx ctx, long id, int page) throws Exception {
        var favorite = users.favorite(ctx.user, id);
        if (favorite.isEmpty()) {
            favorites(ctx, 0);
            return;
        }
        var cameras = expand(ctx.user, List.of(id));
        if (cameras.isEmpty()) {
            ctx.toast = ctx.t.get("toast.cameraGone");
            return;
        }
        screens.cameras.chooseCamera(ctx, cameras, "fo:" + id + ":", page, "favs:0",
                ctx.t.get("favorites.segment", Views.html(favorite.get().label()), cameras.size()));
    }

    /**
     * Pide el nuevo nombre de un favorito.
     *
     * @param ctx contexto de la acción
     * @param id identificador del favorito
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void askRename(Ctx ctx, long id) throws Exception {
        var favorite = users.favorite(ctx.user, id);
        if (favorite.isEmpty()) {
            favorites(ctx, 0);
            return;
        }
        ctx.s.prompt = "rename";
        ctx.s.promptArg = String.valueOf(id);
        out.text(ctx.target, ctx.t.get("favorites.renamePrompt", Views.html(favorite.get().label())),
                back(ctx, "fe:" + id));
    }

    /**
     * Renombra un favorito (sin caracteres de control y con 40 caracteres como máximo).
     *
     * @param ctx contexto de la acción
     * @param id identificador del favorito
     * @param label nombre escrito por el usuario
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void renameFavorite(Ctx ctx, long id, String label) throws Exception {
        String clean = label.replaceAll("[\\p{Cntrl}]", "").strip();
        if (!clean.isEmpty()) {
            users.renameFavorite(ctx.user, id, Views.shorten(clean, 40));
        }
        editFavorite(ctx, id);
    }

    /**
     * Ficha de un favorito: su grupo y los botones para renombrarlo, moverlo de grupo o eliminarlo.
     *
     * @param ctx contexto de la acción
     * @param id identificador del favorito
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void editFavorite(Ctx ctx, long id) throws Exception {
        var t = ctx.t;
        var favorite = users.favorite(ctx.user, id);
        if (favorite.isEmpty()) {
            favorites(ctx, 0);
            return;
        }
        var f = favorite.get();
        var g = f.grouped() ? users.group(ctx.user, f.group()) : Optional.<UserRepository.Group>empty();
        String groupName = g.map(x -> Views.html(x.name())).orElse(t.get("favorites.noGroup"));
        out.text(ctx.target, t.get("favorites.edit", Views.html(f.label()), groupName), new Keyboard()
                .row(t.get("btn.renameFavorite"), "fr:" + id, t.get("btn.moveToGroup"), "fgm:" + id)
                .row(t.get("btn.remove"), "fd:" + id)
                .add(backRow(ctx, g.map(x -> "fg:" + x.id()).orElse("favs:0"))));
    }

    // ================================================================ Grupos de favoritos

    /**
     * Paso 1 de «Guardar en un grupo»: marcar las cámaras cercanas que se quieren guardar.
     *
     * @param ctx contexto de la acción
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void groupPickCameras(Ctx ctx) throws Exception {
        var t = ctx.t;
        if (ctx.s.nearCameras.isEmpty()) {
            screens.nearby.askLocation(ctx, "near");
            return;
        }
        var keyboard = new Keyboard();
        for (Camera c : ctx.s.nearCameras) {
            boolean on = ctx.s.groupCameras.contains(c.id());
            keyboard.row((on ? ctx.mark(true) : "⬜ ") + ctx.v.cameraButton(c), "ngt:" + c.id() + ":" + ctx.s.nearSeq);
        }
        if (!ctx.s.groupCameras.isEmpty()) {
            keyboard.row(t.get("btn.continue"), "ngc");
        }
        keyboard.add(backRow(ctx, "near"));
        out.text(ctx.target, t.get("groups.pick"), keyboard);
    }

    /**
     * Comprueba si un botón pertenece a una búsqueda «Cerca de mí» anterior a la última.
     * Si es así, avisa con una notificación y muestra la lista actual, en lugar de actuar sobre cámaras
     * distintas de las que el usuario veía.
     *
     * @param ctx contexto de la acción
     * @param a acción partida por «:», con la versión de la lista en la posición 1 (si la lleva)
     * @return {@code true} si el botón estaba caducado
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    boolean staleNearList(Ctx ctx, String[] a) throws Exception {
        if (a.length > 1 && !a[1].equals(String.valueOf(ctx.s.nearSeq))) {
            ctx.toast = ctx.t.get("toast.staleList");
            if (ctx.s.nearCameras.isEmpty()) {
                screens.nearby.askLocation(ctx, "near");
            } else {
                screens.nearby.nearby(ctx, ctx.s.location);
            }
            return true;
        }
        return false;
    }

    /**
     * Marca o desmarca una cámara para guardarla en un grupo.
     *
     * @param ctx contexto de la acción
     * @param id identificador de la cámara
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void toggleGroupCamera(Ctx ctx, String id) throws Exception {
        var selected = new ArrayList<>(ctx.s.groupCameras);
        if (!selected.remove(id)) {
            selected.add(id);
        }
        ctx.s.groupCameras = List.copyOf(selected);
        // Se están marcando cámaras cercanas: un favorito que se iba a mover en otra elección ya no cuenta.
        ctx.s.groupFavorite = 0;
        ctx.s.groupBack = "";
        groupPickCameras(ctx);
    }

    /**
     * Paso 2: elegir el grupo.
     * Ofrece los grupos del usuario, los nombres habituales que aún no tiene (casa, trabajo, universidad) y
     * escribir otro nombre.
     * Sirve tanto para las cámaras cercanas marcadas como para mover un favorito.
     *
     * @param ctx contexto de la acción
     * @param page página de la lista de grupos, desde 0
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void groupChoose(Ctx ctx, int page) throws Exception {
        long favoriteId = ctx.s.groupFavorite;
        if (favoriteId == 0 && ctx.s.groupCameras.isEmpty()) {
            groupPickCameras(ctx);
            return;
        }
        var favorite = users.favorite(ctx.user, favoriteId); // Vacío con 0: los identificadores empiezan en 1.
        if (favoriteId != 0 && favorite.isEmpty()) {
            favorites(ctx, 0);
            return;
        }
        var keyboard = groupKeyboard(ctx, favorite.map(Favorite::group).orElse(0L), page);
        boolean single = favoriteId != 0 || !ctx.s.groupBack.isEmpty(); // Un favorito o la cámara que se veía.
        String what = groupSubject(ctx, favorite, single) + (favoriteId == 0 ? movingNote(ctx, single) : "");
        keyboard.add(backRow(ctx, groupChooseBack(ctx, favoriteId)));
        out.text(ctx.target, ctx.t.get(single ? "groups.chooseOne" : "groups.choose", what), keyboard);
    }

    /**
     * Aviso de que alguna de las cámaras marcadas ya está en otro grupo y se moverá: un favorito pertenece a
     * un solo grupo.
     *
     * @param ctx contexto de la acción
     * @param single se guarda una sola cámara
     * @return el aviso con su salto de línea delante, o vacío si no se mueve ninguna
     */
    private String movingNote(Ctx ctx, boolean single) {
        long moving = users.favorites(ctx.user).stream()
                .filter(f -> f.grouped() && ctx.s.groupCameras.contains(f.camera())).count();
        if (moving == 0) {
            return "";
        }
        return "\n" + (single ? ctx.t.get("groups.willMoveOne") : ctx.t.get("groups.willMove", moving));
    }

    /**
     * Adónde vuelve «Atrás» al elegir grupo: a la cámara que se veía, a la lista de cámaras marcadas o al
     * favorito.
     *
     * @param ctx contexto de la acción
     * @param favoriteId favorito que se mueve, o 0
     * @return la acción del botón
     */
    private static String groupChooseBack(Ctx ctx, long favoriteId) {
        if (!ctx.s.groupBack.isEmpty()) {
            return ctx.s.groupBack;
        }
        return favoriteId == 0 ? "ngl" : "fe:" + favoriteId;
    }

    /**
     * Teclado para elegir grupo: los demás grupos del usuario, paginados; los nombres sugeridos que aún no
     * existen; «Nuevo grupo» y, si el favorito ya está en uno, «Sin grupo».
     *
     * @param ctx contexto de la acción
     * @param current grupo actual del favorito, o 0
     * @param page página de la lista de grupos, desde 0
     * @return el teclado, sin la fila «Atrás»
     */
    private Keyboard groupKeyboard(Ctx ctx, long current, int page) {
        var t = ctx.t;
        var groups = users.groups(ctx.user);
        var keyboard = new Keyboard();
        var others = groups.stream().filter(g -> g.id() != current).toList();
        keyboard.grid(page(others, page, GROUPS_PER_PAGE).stream()
                .map(g -> Button.of("📁 " + Views.shorten(g.name(), MAX_GROUP_NAME), "gpk:" + g.id())).toList(), 2);
        pager(ctx, keyboard, "gch:", page, others.size(), GROUPS_PER_PAGE);
        var suggestions = new ArrayList<Button>();
        for (int i = 1; i <= 3; i++) {
            String name = t.get("group.name." + i);
            if (groups.stream().noneMatch(g -> Roads.fold(g.name()).equals(Roads.fold(name)))) {
                suggestions.add(Button.of(t.get("group.suggest." + i), "gps:" + i));
            }
        }
        keyboard.add(suggestions);
        keyboard.row(t.get("btn.newGroup"), "gpt");
        if (current != 0) {
            keyboard.row(t.get("btn.noGroup"), "gp0");
        }
        return keyboard;
    }

    /**
     * Qué se va a agrupar, para el texto de la pregunta: el favorito, la cámara que se veía o cuántas
     * cámaras.
     *
     * @param ctx contexto de la acción
     * @param favorite favorito que se está editando, si lo hay
     * @param single se agrupa un solo elemento (un favorito o la cámara que se veía)
     * @return el texto
     */
    private String groupSubject(Ctx ctx, Optional<Favorite> favorite, boolean single) {
        var t = ctx.t;
        if (favorite.isPresent()) {
            return t.get("groups.chooseFavorite", Views.html(favorite.get().label()));
        }
        if (single) {
            return feeds.cameras().get(ctx.s.groupCameras.getFirst())
                    .map(c -> t.get("groups.chooseCamera", ctx.v.cameraTitle(c)))
                    .orElse(ctx.v.count(1, "groups.cameras"));
        }
        return ctx.v.count(ctx.s.groupCameras.size(), "groups.cameras");
    }

    /**
     * Aplica el grupo elegido: guarda las cámaras marcadas como favoritos de ese grupo (las que ya lo eran se
     * mueven a él) o mueve el favorito que se estaba editando.
     * Con {@code groupId = 0} el favorito queda sin grupo.
     *
     * @param ctx contexto de la acción
     * @param groupId identificador del grupo elegido, o 0 para ninguno
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void applyGroup(Ctx ctx, long groupId) throws Exception {
        long favoriteId = ctx.s.groupFavorite;
        if (favoriteId == 0) {
            saveCamerasToGroup(ctx, groupId);
            return;
        }
        users.setFavoriteGroup(ctx.user, favoriteId, groupId);
        ctx.s.groupFavorite = 0;
        if (groupId == 0) {
            ctx.toast = ctx.t.get("toast.leftGroup");
            editFavorite(ctx, favoriteId);
            return;
        }
        users.group(ctx.user, groupId).ifPresent(g -> ctx.toast = ctx.t.get("toast.savedToGroup", g.name()));
        group(ctx, groupId, 0);
    }

    /**
     * Guarda en el grupo las cámaras marcadas y abre el grupo.
     * Se resuelven contra el catálogo actual y se guardan en una sola operación; las que ya no existen se
     * cuentan en el aviso.
     *
     * @param ctx contexto de la acción
     * @param groupId grupo elegido, o 0 si no se eligió ninguno
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    private void saveCamerasToGroup(Ctx ctx, long groupId) throws Exception {
        if (groupId == 0 || ctx.s.groupCameras.isEmpty()) {
            groupPickCameras(ctx);
            return;
        }
        var catalog = feeds.cameras();
        var batch = new ArrayList<UserRepository.NewFavorite>();
        for (String id : ctx.s.groupCameras) {
            catalog.get(id).ifPresent(c -> batch.add(new UserRepository.NewFavorite(
                    Messenger.stripEmoji(ctx.v.cameraButton(c)), c.id(), Roads.key(c.road()), c.hasPk() ? c.pk() : 0)));
        }
        int missing = ctx.s.groupCameras.size() - batch.size();
        ctx.s.groupCameras = List.of();
        ctx.s.groupBack = "";
        var known = users.favorites(ctx.user);
        long added = batch.stream().filter(c -> known.stream().noneMatch(f -> f.camera().equals(c.camera()))).count();
        if (known.size() + added > MAX_FAVORITES) {
            ctx.toast = ctx.t.get("toast.favoritesFull", MAX_FAVORITES);
        } else {
            ctx.toast = savedToast(ctx, groupId, users.saveToGroup(ctx.user, batch, groupId), missing);
        }
        group(ctx, groupId, 0);
    }

    /**
     * Aviso tras guardar cámaras en un grupo: cuántas, cuántas se movieron de otro y cuántas ya no existían.
     *
     * @param ctx contexto de la acción
     * @param groupId grupo
     * @param saved cuántas se añadieron y se movieron
     * @param missing cuántas ya no estaban en el catálogo
     * @return el aviso
     */
    private String savedToast(Ctx ctx, long groupId, UserRepository.GroupSave saved, int missing) {
        var t = ctx.t;
        String name = users.group(ctx.user, groupId).map(UserRepository.Group::name).orElse("");
        int count = saved.added() + saved.moved();
        var toast = new StringBuilder(count == 1 ? t.get("toast.savedToGroup", name)
                : t.get("toast.savedToGroupCount", count, name));
        if (saved.moved() > 0) {
            toast.append(" · ").append(t.get("toast.movedFromGroup", saved.moved()));
        }
        if (missing > 0) {
            toast.append(" · ").append(t.get("toast.unavailable", missing));
        }
        return toast.toString();
    }

    /**
     * Favoritos (identificadores) de un grupo del usuario.
     *
     * @param user identificador de Telegram del usuario
     * @param groupId identificador del grupo
     * @return los identificadores de sus favoritos
     */
    List<Long> groupFavorites(long user, long groupId) {
        return users.favorites(user).stream().filter(f -> f.group() == groupId).map(Favorite::id).toList();
    }

    /**
     * Pantalla de un grupo: sus favoritos, el álbum con todas sus cámaras y las opciones del grupo.
     *
     * @param ctx contexto de la acción
     * @param id identificador del grupo
     * @param page página, desde 0
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void group(Ctx ctx, long id, int page) throws Exception {
        var t = ctx.t;
        var g = users.group(ctx.user, id);
        if (g.isEmpty()) {
            favorites(ctx, 0);
            return;
        }
        var members = users.favorites(ctx.user).stream().filter(f -> f.group() == id).toList();
        var cameras = expand(ctx.user, members.stream().map(Favorite::id).toList());
        var keyboard = new Keyboard();
        if (!cameras.isEmpty()) {
            keyboard.row(t.get("btn.groupAlbum", cameras.size()), "fga:" + id);
        }
        for (Favorite f : page(members, page, 8)) {
            keyboard.row((f.isSegment() ? "🛣️ " : "📷 ") + Views.shorten(f.label(), 40), "fo:" + f.id(),
                    "✏️", "fe:" + f.id(), "🗑", "fd:" + f.id()).together();
        }
        pager(ctx, keyboard, "fg:" + id + ":", page, members.size(), 8);
        keyboard.row(t.get("btn.renameGroup"), "fgr:" + id, t.get("btn.removeGroup"), "fgx:" + id);
        keyboard.add(backRow(ctx, "favs:0"));
        out.text(ctx.target, t.get("groups.title", Views.html(g.get().name()), ctx.v.count(cameras.size(),
                "groups.cameras")), keyboard);
    }

    /**
     * Pide el nombre de un grupo.
     *
     * @param ctx contexto de la acción
     * @param purpose {@code group-new} (grupo nuevo para lo que se está guardando) o {@code group-rename}
     * @param id      grupo que se renombra (0 si es nuevo)
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void askGroupName(Ctx ctx, String purpose, long id) throws Exception {
        ctx.s.prompt = purpose;
        ctx.s.promptArg = String.valueOf(id);
        String text = purpose.equals("group-new") ? ctx.t.get("groups.namePrompt")
                : ctx.t.get("groups.renamePrompt", users.group(ctx.user, id).map(g -> Views.html(g.name())).orElse(""));
        String back;
        if (!purpose.equals("group-new")) {
            back = "fg:" + id;
        } else if (ctx.s.groupFavorite != 0) {
            back = "fgm:" + ctx.s.groupFavorite;
        } else {
            back = ctx.s.groupCameras.isEmpty() ? "favs:0" : "ngc";
        }
        out.text(ctx.target, text, back(ctx, back));
    }

    /**
     * Nombre escrito por el usuario sin caracteres de control ni espacios sobrantes, y con {@code max}
     * caracteres.
     *
     * @param text texto escrito por el usuario
     * @param max longitud máxima, en caracteres
     * @return el nombre limpio (puede quedar vacío)
     */
    static String cleanName(String text, int max) {
        String clean = text.replaceAll("[\\p{Cntrl}]", "").replaceAll("\\s+", " ").strip();
        return clean.isEmpty() ? "" : Views.shorten(clean, max);
    }

    /**
     * Pide confirmación antes de eliminar.
     *
     * @param ctx contexto de la acción
     * @param id identificador del favorito
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void confirmRemove(Ctx ctx, long id) throws Exception {
        var favorite = users.favorite(ctx.user, id);
        if (favorite.isEmpty()) {
            favorites(ctx, 0);
            return;
        }
        var f = favorite.get();
        String cancel = f.grouped() ? "fg:" + f.group() : "favs:0";
        out.text(ctx.target, ctx.t.get("favorites.removeConfirm", Views.html(f.label())),
                new Keyboard().row(ctx.t.get("btn.confirmRemove"), "fdy:" + id, ctx.t.get("btn.cancel"), cancel)
                        .row(ctx.t.get("btn.home"), "menu"));
    }

    /**
     * Elimina un favorito confirmado y vuelve a su grupo (si el grupo sigue teniendo favoritos) o a la lista
     * de favoritos.
     *
     * @param ctx contexto de la acción
     * @param id identificador del favorito
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void removeFavorite(Ctx ctx, long id) throws Exception {
        long groupId = users.favorite(ctx.user, id).map(Favorite::group).orElse(0L);
        users.removeFavorite(ctx.user, id);
        ctx.toast = ctx.t.get("toast.removed");
        if (groupId != 0 && users.group(ctx.user, groupId).isPresent()) {
            group(ctx, groupId, 0);
        } else {
            favorites(ctx, 0);
        }
    }

    /**
     * Pide confirmación antes de eliminar un grupo con todos sus favoritos.
     *
     * @param ctx contexto de la acción
     * @param id identificador del grupo
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void confirmRemoveGroup(Ctx ctx, long id) throws Exception {
        var g = users.group(ctx.user, id);
        if (g.isEmpty()) {
            favorites(ctx, 0);
            return;
        }
        var t = ctx.t;
        out.text(ctx.target, t.get("groups.removeConfirm", Views.html(g.get().name()),
                ctx.v.count(g.get().favorites(), "groups.favorites")), new Keyboard()
                .row(t.get("btn.confirmRemove"), "fgxy:" + id, t.get("btn.cancel"), "fg:" + id)
                .row(t.get("btn.home"), "menu"));
    }

    /**
     * Elimina un grupo con todos sus favoritos (ya confirmado) y vuelve a la lista de favoritos.
     *
     * @param ctx contexto de la acción
     * @param id identificador del grupo
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void removeGroup(Ctx ctx, long id) throws Exception {
        String name = users.group(ctx.user, id).map(UserRepository.Group::name).orElse("");
        int removed = users.deleteGroup(ctx.user, id);
        if (removed > 0) {
            ctx.toast = ctx.t.get("toast.groupRemoved", name, ctx.v.count(removed, "groups.favorites"));
        }
        favorites(ctx, 0);
    }

    /**
     * «Guardar en un grupo» desde la ficha de una cámara: elige el grupo de la cámara que se está viendo (si
     * ya era favorita, se mueve a ese grupo).
     * «Atrás» vuelve a la cámara.
     *
     * @param ctx contexto de la acción
     * @param cameraId identificador de la cámara
     * @throws Exception si Telegram rechaza el envío o falla la red
     */
    void cameraToGroup(Ctx ctx, String cameraId) throws Exception {
        if (feeds.cameras().get(cameraId).isEmpty()) {
            ctx.toast = ctx.t.get("toast.cameraGone");
            return;
        }
        ctx.s.groupCameras = List.of(cameraId);
        ctx.s.groupFavorite = 0;
        ctx.s.groupBack = "cam:" + cameraId;
        groupChoose(ctx, 0);
    }

    /**
     * Empieza a elegir el grupo de nuevo, sin restos de una elección anterior que se dejó a medias.
     *
     * @param ctx contexto de la acción
     * @param favorite favorito que se va a mover de grupo, o 0 si se van a guardar cámaras cercanas
     */
    private static void startGrouping(Ctx ctx, long favorite) {
        ctx.s.groupCameras = List.of();
        ctx.s.groupFavorite = favorite;
        ctx.s.groupBack = "";
    }
}
