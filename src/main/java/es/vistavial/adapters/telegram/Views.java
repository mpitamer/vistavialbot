/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.application.TrafficLevel;
import es.vistavial.domain.Camera;
import es.vistavial.domain.Direction;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.domain.IncidentType;
import es.vistavial.domain.Roads;
import es.vistavial.domain.Severity;
import es.vistavial.ports.TrafficSource;
import es.vistavial.ports.TrafficSource.PanelMessage;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Formato de los mensajes (HTML de Telegram) en el idioma del usuario.
 *
 * <p>Pautas de accesibilidad aplicadas: cada icono va acompañado de texto, el color nunca es la única señal,
 * los textos en mayúsculas de las fuentes se convierten a formato de frase y los mensajes usan líneas cortas
 * con la información más importante al principio.
 */
public final class Views {

    /** Límite de Telegram para pies de foto. */
    public static final int CAPTION_LIMIT = 1024;
    /** Límite de Telegram para mensajes de texto. */
    public static final int TEXT_LIMIT = 4096;
    /** Antigüedad a partir de la cual se avisa de que una imagen puede estar congelada. */
    static final Duration STALE_IMAGE = Duration.ofMinutes(30);

    /** Textos del idioma. */
    private final Texts t;
    /** Instante de referencia para las antigüedades y el semáforo. */
    private final Instant now;
    /** {@code true} si el usuario usa lectura simplificada. */
    private final boolean plain;
    /** Espacios y saltos de línea seguidos, que en algunos textos se reducen a un espacio. */
    private static final Pattern SPACES = Pattern.compile("\\s+");
    /** Etiquetas HTML, que se quitan al recortar un mensaje como texto plano. */
    private static final Pattern TAGS = Pattern.compile("<[^>]+>");
    /** Palabras que conservan las mayúsculas al pasar a frase: las que llevan cifras y las carreteras («A-6»). */
    private static final Pattern KEPT_WORD = Pattern.compile(".*\\d.*|[A-Z]{1,2}-.*");
    /** Paso de minúscula a mayúscula dentro de un código DATEX II («roadClosed»). */
    private static final Pattern CAMEL_CASE = Pattern.compile("([a-z])([A-Z])");

    /**
     * Vistas sin lectura simplificada.
     *
     * @param texts textos del idioma
     * @param now instante de referencia
     */
    public Views(Texts texts, Instant now) {
        this(texts, now, false);
    }

    /**
     * Crea las vistas de un usuario.
     *
     * @param texts textos del idioma
     * @param now instante de referencia
     * @param plain lectura simplificada: como los emojis se eliminan, el sentido de los botones de cámara se
     * escribe con palabras («creciente») en lugar de con una flecha
     */
    public Views(Texts texts, Instant now, boolean plain) {
        this.t = texts;
        this.now = now;
        this.plain = plain;
    }

    /**
     * Escapa {@code &}, {@code <} y {@code >} para incluir un texto de la fuente o del usuario en un mensaje
     * HTML.
     *
     * @param text texto; puede ser {@code null}
     * @return el texto escapado (cadena vacía si es {@code null})
     */
    public static String html(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /**
     * Recorta un texto plano a {@code max} caracteres, terminando en «…».
     * Nunca parte un emoji por la mitad (un par sustituto UTF-16 cortado haría que Telegram rechazara el
     * mensaje).
     *
     * @param text texto sin etiquetas HTML (para HTML, véase {@link #shortenHtml(String, int)})
     * @param max  longitud máxima, incluido el «…»
     * @return el texto recortado, o el original si ya cabía
     */
    public static String shorten(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int end = Math.max(0, max - 1);
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end).strip() + "…";
    }

    /**
     * Recorta un mensaje HTML a {@code max} caracteres quitando líneas completas del final.
     * Cada línea de los mensajes del bot abre y cierra sus propias etiquetas, así que el resultado sigue
     * siendo HTML válido.
     * Si la primera línea ya es demasiado larga, se recorta como texto plano tras quitar sus etiquetas.
     *
     * @param html mensaje en HTML de Telegram
     * @param max longitud máxima, incluidas las etiquetas
     * @return el mensaje recortado, o el original si ya cabía
     */
    public static String shortenHtml(String html, int max) {
        if (html.length() <= max) {
            return html;
        }
        var out = new StringBuilder();
        for (String line : html.split("\n", -1)) {
            // Se reservan el salto de línea (salvo en la primera) y el «\n…» final.
            if (out.length() + (out.isEmpty() ? 0 : 1) + line.length() + 2 > max) {
                break;
            }
            if (!out.isEmpty()) {
                out.append('\n');
            }
            out.append(line);
        }
        if (out.isEmpty()) {
            String plain = shorten(TAGS.matcher(html).replaceAll(""), max);
            // Sin partir una entidad («&am…»): Telegram rechazaría el mensaje entero.
            int amp = plain.lastIndexOf('&');
            return amp >= 0 && plain.indexOf(';', amp) < 0 ? plain.substring(0, amp).strip() + "…" : plain;
        }
        return out.toString().strip() + "\n…";
    }

    /**
     * Convierte «VELOCIDAD CONTROLADA POR RADAR» en «Velocidad controlada por radar», respetando «A-6» o «KM
     * 20».
     *
     * @param text texto de la fuente
     * @return el texto en formato de frase
     */
    static String sentenceCase(String text) {
        if (text == null || text.isBlank() || !text.equals(text.toUpperCase(Locale.ROOT))) {
            return text == null ? "" : text.strip();
        }
        var out = new ArrayList<String>();
        boolean capitalise = true;
        for (String word : SPACES.split(text.strip())) {
            out.add(sentenceWord(word, capitalise));
            capitalise = word.endsWith(".") || word.endsWith("·");
        }
        return String.join(" ", out);
    }

    /**
     * Una palabra de {@link #sentenceCase}: se conservan las que llevan cifras, las carreteras y «DGT»; las
     * demás pasan a minúsculas, con la inicial en mayúscula si empiezan frase.
     *
     * @param word palabra en mayúsculas, no vacía
     * @param capitalise la palabra empieza frase
     * @return la palabra
     */
    private static String sentenceWord(String word, boolean capitalise) {
        if (KEPT_WORD.matcher(word).matches() || word.equals("DGT")) {
            return word;
        }
        String lower = word.toLowerCase(Locale.of("es"));
        return capitalise ? Character.toUpperCase(lower.charAt(0)) + lower.substring(1) : lower;
    }

    // ---------------------------------------------------------------- Cámaras

    /**
     * Sentido con icono y texto: «⬆️ Creciente».
     *
     * @param d sentido
     * @return el texto
     */
    public String direction(Direction d) {
        return t.get("direction." + d.name());
    }

    /**
     * Nombre del sentido sin icono («Creciente», «Ambos»), para usarlo dentro de otra etiqueta.
     *
     * @param d sentido
     * @return el nombre
     */
    public String directionName(Direction d) {
        return t.get("directionName." + d.name());
    }

    /**
     * Etiqueta compacta para botones: «A-62 · PK 25,3 ⬇️».
     *
     * @param c cámara
     * @return la etiqueta
     */
    public String cameraButton(Camera c) {
        if (!c.hasPk()) {
            return shorten(c.road() + (c.destination().isBlank() ? "" : " · " + Roads.titleCase(c.destination())), 48);
        }
        return c.road() + " · PK " + t.pk(c.pk()) + directionSuffix(c.direction());
    }

    /**
     * Título de una cámara: «A-62 · PK 25,3».
     *
     * @param c cámara
     * @return el título
     */
    public String cameraTitle(Camera c) {
        return c.hasPk() ? t.get("camera.title", html(c.road()), t.pk(c.pk())) : html(c.road());
    }

    /**
     * Sentido de circulación: «⬇️ Decreciente».
     * El destino de la señalización («hacia Bailén») no se muestra: con el PK y el sentido ya se identifica
     * la cámara, y el destino lejano confunde más que orienta.
     *
     * @param c cámara
     * @return el sentido con icono
     */
    public String cameraDirection(Camera c) {
        return c.direction() == Direction.UNKNOWN ? "" : direction(c.direction());
    }

    /**
     * Pie de foto de una cámara (siempre por debajo de {@link #CAPTION_LIMIT}):
     *
     * <pre>
     * 📷 A-62 · PK 25,3 · 📌 Burgos
     * ⬇️ Decreciente
     * 🕒 Imagen de las 19:59 · hace 1 min
     * 🔴 Cortes de tráfico · 1 incidencia a menos de 5 km
     * ⛔ Corte de tráfico · A-62 PK 24–26
     * Fuente: DGT · 🚗 Consulta con el vehículo detenido
     * </pre>
     *
     * @param c cámara
     * @param capturedAt hora de captura de la imagen, o {@code null} si no se conoce
     * @param nearby incidencias que afectan a la cámara
     * @param incidentsUpdated hora de descarga del parte, o {@code null}
     * @param passenger el usuario confirmó que viaja como acompañante (se indica en el pie)
     * @return el pie de foto en HTML de Telegram
     */
    public String caption(Camera c, Instant capturedAt, List<Incident> nearby, Instant incidentsUpdated,
            boolean passenger) {
        return caption(c, capturedAt, false, nearby, incidentsUpdated, passenger);
    }

    /**
     * Pie de foto de una cámara, indicando si la imagen es de respaldo.
     *
     * @param c cámara
     * @param capturedAt hora de captura de la imagen, o {@code null} si no se conoce
     * @param fallback no se pudo comprobar si había una imagen más reciente: se muestra la última disponible
     * y se indica así, en lugar de la hora de consulta, para no presentarla como actual
     * @param nearby incidencias que afectan a la cámara
     * @param incidentsUpdated hora de descarga del parte, o {@code null}
     * @param passenger el usuario confirmó que viaja como acompañante (se indica en el pie)
     * @return el pie de foto en HTML de Telegram
     */
    public String caption(Camera c, Instant capturedAt, boolean fallback, List<Incident> nearby,
            Instant incidentsUpdated, boolean passenger) {
        var lines = new ArrayList<String>();
        String place = c.hasPk() ? Roads.titleCase(c.province()) : Roads.titleCase(c.destination());
        lines.add("📷 <b>" + cameraTitle(c) + "</b>" + (place.isBlank() ? "" : " · 📌 " + html(place)));
        String direction = cameraDirection(c);
        if (!direction.isEmpty()) {
            lines.add(direction);
        } else if (c.hasPk()) {
            // Cámaras de Cataluña y del País Vasco: sin sentido publicado, no se puede ofrecer el contrario.
            lines.add(t.get("caption.noDirection"));
        }
        lines.add(imageTime(capturedAt, fallback));
        lines.add(levelLine(nearby, incidentsUpdated, "caption.zone"));
        nearby.stream().limit(2).forEach(i -> lines.add(incidentShort(i)));
        if (nearby.size() > 2) {
            lines.add(t.get("caption.more", nearby.size() - 2));
        }
        lines.add(t.get(passenger ? "caption.footerPassenger" : "caption.footer", html(c.source())));
        return shortenHtml(String.join("\n", lines), CAPTION_LIMIT);
    }

    /**
     * Línea de la hora de la imagen: «🕒 Imagen de las 19:59 · hace 1 min».
     * Si es de respaldo (no se pudo comprobar si había otra más reciente) o tiene más de
     * {@link #STALE_IMAGE}, lo advierte en lugar de presentarla como actual; si la fuente no publica la hora
     * de captura, indica la de la consulta.
     * La comparten los pies de cámara y de accidente.
     *
     * @param capturedAt hora de captura de la imagen, o {@code null} si no se conoce
     * @param fallback la imagen es la última disponible porque no se pudo comprobar si había otra más
     * reciente
     * @return la línea
     */
    private String imageTime(Instant capturedAt, boolean fallback) {
        if (fallback) {
            return capturedAt == null ? t.get("caption.fallback")
                    : t.get("caption.fallbackAt", t.clock(capturedAt), t.age(capturedAt, now));
        }
        if (capturedAt != null && capturedAt.isBefore(now.minus(STALE_IMAGE))) {
            return t.get("caption.stale", t.age(capturedAt, now));
        }
        return capturedAt != null ? t.get("caption.time", t.clock(capturedAt), t.age(capturedAt, now))
                : t.get("caption.timeUnknown", t.clock(now));
    }

    /**
     * Pie de foto de la cámara más próxima a un accidente: primero la ficha completa del accidente
     * ({@link #incidentCard}, con el icono de corte si obligó a cortar la carretera) y después qué cámara es,
     * su sentido, a qué distancia está del accidente y la hora de la imagen.
     * A diferencia del pie de una cámara, no repite el semáforo ni las demás incidencias de la zona: la foto
     * se abre por este accidente.
     * Se recorta, sin romper las etiquetas, a {@link #CAPTION_LIMIT}.
     *
     * <pre>
     * 💥 Accidente · A-4 PK 26
     * ⬆️ Creciente · Getafe (Madrid)
     * 🕒 desde hoy a las 18:40
     *
     * 📷 A-4 · PK 26,8 · a 0,8 km del accidente
     * 🕒 Imagen de las 19:59 · hace 1 min
     * Fuente: DGT · 🚗 Consulta con el vehículo detenido
     * </pre>
     *
     * @param i accidente
     * @param c cámara
     * @param distanceKm distancia de la cámara al accidente
     * @param capturedAt hora de captura de la imagen, o {@code null} si no se conoce
     * @param fallback la imagen es la última disponible porque no se pudo comprobar si había otra más
     * reciente
     * @param passenger el usuario confirmó que viaja como acompañante (se indica en el pie)
     * @return el pie de foto en HTML de Telegram
     */
    public String accidentCaption(Incident i, Camera c, double distanceKm, Instant capturedAt, boolean fallback,
            boolean passenger) {
        var lines = new ArrayList<String>();
        lines.add(incidentCard(i, null));
        lines.add("");
        lines.add("📷 <b>" + cameraTitle(c) + "</b>"
                + directionSuffix(c.direction()) + " · " + accidentDistance(distanceKm));
        lines.add(imageTime(capturedAt, fallback));
        lines.add(t.get(passenger ? "caption.footerPassenger" : "caption.footer", html(c.source())));
        return shortenHtml(String.join("\n", lines), CAPTION_LIMIT);
    }

    /**
     * Distancia de una cámara a un accidente: «en el tramo del accidente» si está dentro (menos de 50 m) o «a
     * 0,8 km del accidente».
     *
     * @param km distancia en kilómetros
     * @return el texto
     */
    public String accidentDistance(double km) {
        return km < 0.05 ? t.get("accidents.atSite") : t.get("accidents.cameraDistance", t.number(km));
    }

    /**
     * Línea de un accidente en las listas: «💥 A-4 PK 26 ⬆️ · Getafe (Madrid) · hace 12 min · 📷 a 0,8 km».
     * El icono es el de su categoría (⛔ si obligó a cortar la carretera); «hace…» cuenta desde el inicio
     * publicado, y se omite si la fuente no lo indica; la última parte es la distancia a la cámara que se
     * mostraría al pulsarlo.
     *
     * @param i accidente
     * @param cameraKm distancia hasta la cámara más próxima, o infinito si no hay ninguna cerca
     * @return la línea en HTML de Telegram
     */
    public String accidentLine(Incident i, double cameraKm) {
        var parts = new ArrayList<String>();
        parts.add(i.type().icon() + " <b>" + html(accidentPlace(i)) + "</b>");
        String place = place(i);
        if (!place.isEmpty()) {
            parts.add(place);
        }
        if (i.start() != null) {
            parts.add(t.get("accidents.ago", t.age(i.start(), now)));
        }
        parts.add(Double.isFinite(cameraKm) ? "📷 " + t.get("distance.km", t.number(cameraKm))
                : t.get("accidents.noCamera"));
        return String.join(" · ", parts);
    }

    /**
     * Etiqueta de un accidente para su botón: «💥 A-4 PK 26 ⬆️ · 📷 0,8 km», recortada a 60 caracteres para que
     * quepa en una fila entera del teclado de un móvil.
     *
     * @param i accidente
     * @param cameraKm distancia hasta la cámara más próxima, o infinito si no hay ninguna cerca
     * @return la etiqueta
     */
    public String accidentButton(Incident i, double cameraKm) {
        String camera = Double.isFinite(cameraKm) ? "📷 " + t.number(cameraKm) + " km" : t.get("accidents.noCamera");
        return shorten(i.type().icon() + " " + accidentPlace(i) + " · " + camera, 60);
    }

    /**
     * Carretera, PK y sentido de un accidente, sin HTML: «A-4 PK 26 ⬆️» (o con el sentido en palabras en la
     * lectura simplificada).
     * Si la fuente no publica la carretera, el municipio.
     *
     * @param i accidente
     * @return el texto
     */
    private String accidentPlace(Incident i) {
        String road = i.road().isBlank() ? Roads.titleCase(i.municipality()) : i.road();
        return (road + pkRange(i)).strip() + (i.direction() == Direction.BOTH ? "" : directionSuffix(i.direction()));
    }

    /**
     * Sentido detrás de un texto: su icono («⬆️») o, en lectura simplificada (que quita los emoji), su nombre
     * («· creciente»), para que no desaparezca.
     *
     * @param d sentido
     * @return el sufijo, o cadena vacía si el sentido no se conoce
     */
    private String directionSuffix(Direction d) {
        return d == Direction.UNKNOWN ? "" : plain ? " · " + directionName(d) : " " + d.icon();
    }

    /**
     * Pie de foto sin modo acompañante; véase {@link #caption(Camera, Instant, List, Instant, boolean)}.
     *
     * @param c cámara
     * @param capturedAt hora de captura de la imagen, o {@code null} si no se conoce
     * @param nearby incidencias que afectan a la cámara
     * @param incidentsUpdated hora de descarga del parte, o {@code null}
     * @return el pie de foto en HTML de Telegram
     */
    public String caption(Camera c, Instant capturedAt, List<Incident> nearby, Instant incidentsUpdated) {
        return caption(c, capturedAt, nearby, incidentsUpdated, false);
    }

    // ---------------------------------------------------------------- Semáforo e incidencias

    /**
     * Nivel del semáforo para las incidencias de una zona.
     *
     * @param incidents incidencias de la zona
     * @param updated hora de descarga del parte, o {@code null}
     * @return el nivel
     */
    public TrafficLevel level(Collection<Incident> incidents, Instant updated) {
        return TrafficLevel.of(incidents, updated, now);
    }

    /**
     * «🟠 Retenciones · 3 incidencias a menos de 5 km» (o el estado sin datos / desactualizado).
     *
     * @param incidents incidencias de la zona
     * @param updated hora de descarga del parte, o {@code null}
     * @param scopeKey clave del texto que describe la zona («a menos de 5 km»)
     * @param scopeArgs argumentos de ese texto
     * @return la línea
     */
    public String levelLine(Collection<Incident> incidents, Instant updated, String scopeKey, Object... scopeArgs) {
        TrafficLevel level = level(incidents, updated);
        String label = level.icon() + " " + t.get("level." + level.name());
        if (level == TrafficLevel.NO_DATA) {
            return label;
        }
        if (level == TrafficLevel.STALE) {
            return label + " · " + t.get("data.age", t.age(updated, now));
        }
        String scope = t.get(scopeKey, scopeArgs);
        String line = incidents.isEmpty() ? label + " " + scope
                : label + " · " + count(incidents.size(), "incidents") + " " + scope;
        return line.strip();
    }

    /**
     * «1 incidencia» / «3 incidencias».
     *
     * @param n cantidad
     * @param key prefijo de la clave del texto (se completa con {@code .one} o {@code .many})
     * @return el texto
     */
    public String count(long n, String key) {
        return t.get(key + (n == 1 ? ".one" : ".many"), t.integer(n));
    }

    /**
     * Recuento por tipo: «⛔ 2 cortes · 🚧 5 obras».
     *
     * @param incidents incidencias
     * @return el recuento
     */
    public String breakdown(Collection<Incident> incidents) {
        Map<IncidentType, Long> counts = new EnumMap<>(IncidentType.class);
        incidents.forEach(i -> counts.merge(i.type(), 1L, Long::sum));
        return counts.entrySet().stream()
                .map(e -> e.getKey().icon() + " " + count(e.getValue(), "count." + e.getKey().name()))
                .collect(Collectors.joining(" · "));
    }

    /**
     * Nombre de una categoría de incidencia: «Corte de tráfico».
     *
     * @param type categoría
     * @return el nombre
     */
    public String typeName(IncidentType type) {
        return t.get("type." + type.name());
    }

    /**
     * Traducción de un código DATEX II; si no hay traducción, el código separado en palabras.
     *
     * @param code código DATEX II («roadClosed»)
     * @return el texto legible
     */
    public String datex(String code) {
        String key = "datex." + code;
        if (t.has(key)) {
            return t.get(key);
        }
        return CAMEL_CASE.matcher(code).replaceAll("$1 $2").toLowerCase(Locale.ROOT);
    }

    /**
     * Tramo afectado: « PK 12–14», « PK 12» o vacío si no se publica.
     *
     * @param i incidencia
     * @return el tramo, con espacio inicial, o cadena vacía
     */
    private String pkRange(Incident i) {
        if (!Double.isFinite(i.fromPk())) {
            return "";
        }
        String lo = t.pk(i.lowPk());
        String hi = t.pk(i.highPk());
        return lo.equals(hi) ? " PK " + lo : " PK " + lo + "–" + hi;
    }

    /**
     * Línea resumida para pies de foto y avisos: «⛔ Corte de tráfico · A-6 PK 12–14».
     *
     * @param i incidencia
     * @return la línea en HTML de Telegram
     */
    public String incidentShort(Incident i) {
        return i.type().icon() + " " + typeName(i.type()) + " · " + html(i.road()) + pkRange(i);
    }

    /**
     * Ficha completa de una incidencia.
     *
     * @param i incidencia
     * @param from punto desde el que se mide la distancia, o {@code null} para no mostrarla
     * @return la ficha en HTML de Telegram
     */
    public String incidentCard(Incident i, GeoPoint from) {
        var lines = new ArrayList<String>();
        lines.add(i.type().icon() + " <b>" + typeName(i.type()) + "</b> · <b>" + html(i.road()) + pkRange(i) + "</b>");
        addIfPresent(lines, cardPlace(i, from));
        addIfPresent(lines, cardDetail(i));
        if (!i.comment().isBlank()) {
            // En una sola línea: shortenHtml recorta por líneas y no debe partir el blockquote.
            String comment = SPACES.matcher(i.comment()).replaceAll(" ");
            lines.add("<blockquote>" + html(shorten(sentenceCase(comment), 300)) + "</blockquote>");
        }
        String time = cardTime(i);
        if (!time.isEmpty()) {
            lines.add("🕒 " + time);
        }
        if (!i.source().equals(TrafficSource.DGT)) {
            lines.add(t.get("incident.source", html(i.source())));
        }
        return String.join("\n", lines);
    }

    /**
     * Línea de situación de una ficha: sentido, lugar y distancia, los que se conozcan.
     *
     * @param i incidencia
     * @param from ubicación del usuario, o {@code null}
     * @return la línea, o cadena vacía
     */
    private String cardPlace(Incident i, GeoPoint from) {
        var where = new ArrayList<String>();
        if (i.direction() != Direction.UNKNOWN) {
            where.add(direction(i.direction()));
        }
        String place = place(i);
        if (!place.isEmpty()) {
            where.add(place);
        }
        if (from != null && i.point() != null) {
            double km = i.distanceKm(from);
            where.add(km < 0.05 ? t.get("distance.onSection") : t.get("distance.km", t.number(km)));
        }
        return String.join(" · ", where);
    }

    /**
     * Línea de detalle de una ficha: los códigos DATEX II traducidos (sin repetir el tipo) y la gravedad si
     * es alta.
     * Comparten línea para que cada ficha ocupe menos.
     *
     * @param i incidencia
     * @return la línea, o cadena vacía
     */
    private String cardDetail(Incident i) {
        String typeName = typeName(i.type());
        String details = i.details().stream().map(this::datex)
                .filter(d -> !d.equalsIgnoreCase(typeName))
                .distinct().collect(Collectors.joining(", "));
        var detail = new ArrayList<String>();
        if (!details.isBlank()) {
            detail.add("<i>" + html(capitalise(details)) + "</i>");
        }
        if (i.severity() == Severity.HIGHEST || i.severity() == Severity.HIGH) {
            detail.add(t.get("severity." + i.severity().name()));
        }
        return String.join(" · ", detail);
    }

    /**
     * Vigencia de una ficha: «desde …», «hasta …» o las dos.
     *
     * @param i incidencia
     * @return el texto, o cadena vacía si no se conoce ninguna fecha
     */
    private String cardTime(Incident i) {
        var time = new ArrayList<String>();
        if (i.start() != null) {
            time.add(t.get("incident.since", t.when(i.start(), now)));
        }
        if (i.end() != null) {
            time.add(t.get("incident.until", t.when(i.end(), now)));
        }
        return String.join(" · ", time);
    }

    /**
     * Añade una línea si no está vacía.
     *
     * @param lines líneas del mensaje
     * @param line línea que se añade
     */
    private static void addIfPresent(List<String> lines, String line) {
        if (!line.isEmpty()) {
            lines.add(line);
        }
    }

    /**
     * Lugar de una incidencia: «Las Rozas de Madrid (Madrid)», solo la provincia o solo el municipio si falta
     * el otro (o si coinciden), o vacío si la fuente no publica ninguno.
     *
     * @param i incidencia
     * @return el lugar en HTML de Telegram, o cadena vacía
     */
    private static String place(Incident i) {
        String place = Roads.titleCase(i.municipality());
        String province = Roads.titleCase(i.province());
        if (!place.isBlank() && !province.isBlank() && !place.equalsIgnoreCase(province)) {
            return html(place + " (" + province + ")");
        }
        return html(province.isBlank() ? place : province);
    }

    /**
     * El texto con la primera letra en mayúscula.
     *
     * @param s texto
     * @return el texto con la primera letra en mayúscula
     */
    private static String capitalise(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    // ---------------------------------------------------------------- Paneles

    /**
     * Ficha de un panel: ubicación, sentido, distancia y mensaje (en formato de frase).
     *
     * @param p panel
     * @return la ficha en HTML de Telegram
     */
    public String panel(PanelMessage p) {
        String where = html(p.road()) + (Double.isFinite(p.pk()) ? " PK " + t.pk(p.pk()) : "");
        String dir = p.direction().isEmpty() ? "" : " · " + direction(Direction.valueOf(p.direction()));
        return "🪧 <b>" + where + "</b>" + dir + " · " + t.get("distance.km", t.number(p.distanceKm())) + "\n«"
                + html(sentenceCase(p.text())) + "»";
    }

    // ---------------------------------------------------------------- Alertas

    /**
     * Describe los días de una alerta: «lunes a viernes», «todos los días», «L, X, V».
     *
     * @param days días ISO concatenados, de {@code 1} (lunes) a {@code 7} (domingo)
     * @return la descripción
     */
    public String days(String days) {
        return switch (days) {
            case "12345" -> t.get("days.work");
            case "1234567" -> t.get("days.all");
            case "67" -> t.get("days.weekend");
            default -> days.chars().mapToObj(c -> t.get("day.short." + (char) c)).collect(Collectors.joining(", "));
        };
    }

    /**
     * Antigüedad de un dato («4 min»), o «—» si no hay fecha.
     *
     * @param updated instante del dato, o {@code null}
     * @return la antigüedad
     */
    public String age(Instant updated) {
        return updated == null ? t.get("age.unknown") : t.age(updated, now);
    }
}
