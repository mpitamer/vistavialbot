/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import es.vistavial.application.CameraCatalog;
import es.vistavial.application.Municipalities;
import es.vistavial.domain.Camera;
import es.vistavial.domain.Municipality;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Describe en pocas palabras lo que pide cada actualización, para el registro de consultas.
 * Los botones se traducen a lo que muestran; los textos y comandos se anotan tal cual.
 */
final class Requests {

    /**
     * Qué muestra cada botón, por el prefijo de su acción.
     * {@code {1}}, {@code {2}}… son sus argumentos.
     * Los que no figuran se anotan como «Botón: prefijo».
     */
    private static final Map<String, String> BUTTONS = Map.ofEntries(
            Map.entry("menu", "Menú"), Map.entry("help", "Ayuda"), Map.entry("accept", "Acepta el aviso de uso"),
            Map.entry("types", "Cámaras: tipos de vía"), Map.entry("grp", "Cámaras: carreteras {1}"),
            Map.entry("road", "Cámaras de la {1}"), Map.entry("rng", "Cámaras de la {1} desde el PK {2}"),
            Map.entry("rnp", "Cámaras de la {1} sin PK"), Map.entry("rl", "Cámaras de la {1} desde el PK {2}"),
            Map.entry("pk", "Cámaras de la {1} en el PK {2}"), Map.entry("segfav", "Guarda un tramo de la {1}"),
            Map.entry("album", "Álbum de cámaras"), Map.entry("loc", "Pide su ubicación"),
            Map.entry("near", "Cerca de mí"), Map.entry("panels", "Paneles cercanos"), Map.entry("route", "Ruta"),
            Map.entry("rres", "Repite la última ruta"), Map.entry("inc", "Incidencias"),
            Map.entry("iprov", "Incidencias por provincia"), Map.entry("iroads", "Incidencias por carretera"),
            Map.entry("ip", "Incidencias en {1}"), Map.entry("ir", "Incidencias de la {1}"),
            Map.entry("iw", "Puertos de montaña"), Map.entry("in", "Incidencias cerca"),
            Map.entry("if", "Incidencias en favoritos"), Map.entry("isearch", "Busca incidencias"),
            Map.entry("acc", "Accidentes"), Map.entry("acl", "Accidentes: pide su ubicación"),
            Map.entry("acn", "Accidentes cerca"), Map.entry("acf", "Accidentes en favoritos"),
            Map.entry("ace", "Accidentes en España"), Map.entry("acr", "Accidentes de la {1}"),
            Map.entry("acp", "Accidentes en {1}"), Map.entry("ac", "Abre un accidente"),
            Map.entry("acv", "Abre un accidente"), Map.entry("aco", "Álbum de un accidente"),
            Map.entry("acs", "Guarda las cámaras de un accidente"), Map.entry("favs", "Favoritos"),
            Map.entry("fo", "Abre un favorito"), Map.entry("fall", "Álbum de favoritos"),
            Map.entry("fg", "Abre un grupo"), Map.entry("fga", "Álbum de un grupo"), Map.entry("alerts", "Alertas"),
            Map.entry("alalb", "Álbum de una alerta"), Map.entry("set", "Ajustes"));
    /** Botones sobre una cámara concreta: se anotan con la cámara. */
    private static final Map<String, String> CAMERA_BUTTONS = Map.of("cam", "Cámara", "nx", "Cámara siguiente a",
            "pv", "Cámara anterior a", "op", "Sentido contrario de", "map", "Mapa de", "fav+", "Guarda",
            "inc5", "Incidencias cerca de");
    /** Botones que solo cambian de página o confirman algo ya anotado: no aportan nada al registro. */
    private static final Set<String> IGNORED = Set.of("noop");
    /** Prefijos de la gestión de favoritos, grupos, alertas y ajustes: basta con saber qué se gestionaba. */
    private static final Map<String, String> MANAGEMENT = Map.of("f", "Gestiona sus favoritos",
            "g", "Gestiona sus grupos", "n", "Gestiona sus grupos", "c", "Gestiona sus grupos",
            "a", "Gestiona sus alertas");

    /** Clase de utilidades: no se instancia. */
    private Requests() {
    }

    /**
     * Lo que pide una actualización.
     * Las ediciones de mensajes (la ubicación en directo que se actualiza sola), el modo inline (Telegram
     * envía una consulta por cada letra que se escribe) y los cambios de página no se anotan.
     *
     * @param update actualización de Telegram
     * @param catalog catálogo de cámaras, para nombrar la cámara de un botón
     * @return la descripción, o vacío si no hay nada que anotar
     */
    static Optional<String> describe(JsonNode update, CameraCatalog catalog) {
        if (update.has("callback_query")) {
            String data = update.at("/callback_query/data").asText("");
            int colon = data.indexOf(':');
            return colon < 0 ? Optional.empty() : button(data.substring(colon + 1), catalog);
        }
        JsonNode m = update.path("message");
        if (!m.at("/chat/type").asText().equals("private")) {
            return Optional.empty(); // El bot solo atiende chats privados.
        }
        if (m.has("location")) {
            JsonNode l = m.path("location");
            return Optional.of(String.format(Locale.ROOT, "Ubicación %.3f, %.3f", l.path("latitude").asDouble(),
                    l.path("longitude").asDouble()));
        }
        String text = m.path("text").asText("").strip();
        return text.isEmpty() ? Optional.empty() : Optional.of(text.startsWith("/") ? text : "«" + text + "»");
    }

    /**
     * Lo que muestra un botón.
     *
     * @param action acción del botón sin la versión del teclado
     * @param catalog catálogo de cámaras
     * @return la descripción, o vacío si el botón no aporta nada
     */
    static Optional<String> button(String action, CameraCatalog catalog) {
        String[] a = action.split(":", -1);
        if (IGNORED.contains(a[0])) {
            return Optional.empty();
        }
        return cameraButton(a, catalog).or(() -> placeButton(a)).or(() -> screenButton(a))
                .or(() -> Optional.of(otherButton(a[0])));
    }

    /**
     * Botón sobre una cámara, con la cámara.
     *
     * @param a acción partida por {@code :}
     * @param catalog catálogo de cámaras
     * @return la descripción, o vacío si no es un botón de cámara
     */
    private static Optional<String> cameraButton(String[] a, CameraCatalog catalog) {
        if (!CAMERA_BUTTONS.containsKey(a[0]) || a.length < 2) {
            return Optional.empty();
        }
        String camera = catalog.get(a[1]).map(Requests::camera).orElse(a[1]);
        return Optional.of(CAMERA_BUTTONS.get(a[0]) + " " + camera);
    }

    /**
     * Botón de un municipio (cerca de él, o sus accidentes), con su nombre.
     *
     * @param a acción partida por {@code :}
     * @return la descripción, o vacío si no es un botón de municipio
     */
    private static Optional<String> placeButton(String[] a) {
        if (!a[0].equals("mun") && !a[0].equals("acm")) {
            return Optional.empty();
        }
        String place = a.length > 1 ? Municipalities.spain().get(a[1]).map(Municipality::name).orElse(a[1]) : "";
        return Optional.of((a[0].equals("mun") ? "Cerca de " : "Accidentes cerca de ") + place);
    }

    /**
     * Botón de una pantalla de {@link #BUTTONS}, con sus argumentos en el texto.
     *
     * @param a acción partida por {@code :}
     * @return la descripción, o vacío si el prefijo no figura
     */
    private static Optional<String> screenButton(String[] a) {
        String template = BUTTONS.get(a[0]);
        if (template == null) {
            return Optional.empty();
        }
        for (int i = 1; i < a.length; i++) {
            template = template.replace("{" + i + "}", a[i]);
        }
        return Optional.of(template.replaceAll(" ?\\{\\d}", ""));
    }

    /**
     * Los demás botones: la gestión de favoritos, grupos, alertas o ajustes, o el prefijo si no es ninguno.
     *
     * @param prefix prefijo de la acción
     * @return la descripción
     */
    private static String otherButton(String prefix) {
        String management = MANAGEMENT.get(prefix.substring(0, Math.min(1, prefix.length())));
        if (management != null) {
            return management;
        }
        return prefix.startsWith("set") || prefix.matches("rad|cnt|pdir|warn.*|lang|plain")
                ? "Cambia sus ajustes" : "Botón: " + prefix;
    }

    /**
     * Nombre corto de una cámara: carretera y PK, o carretera y lugar si no tiene PK.
     *
     * @param c cámara
     * @return el nombre
     */
    private static String camera(Camera c) {
        return c.hasPk() ? String.format(Locale.ROOT, "%s PK %.1f", c.road(), c.pk()).replace('.', ',')
                : c.road() + " " + c.destination();
    }
}
