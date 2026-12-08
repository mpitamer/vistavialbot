/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import static es.vistavial.TestData.camera;
import static es.vistavial.TestData.incident;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import es.vistavial.domain.Camera;
import es.vistavial.domain.Direction;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.domain.IncidentType;
import es.vistavial.domain.Severity;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/** Pruebas del formato de los mensajes. */
class ViewsTest {

    private static final Instant NOW = Instant.parse("2026-11-30T19:00:00Z");
    private final Views es = new Views(Texts.ES, NOW);
    private final Views en = new Views(Texts.EN, NOW);

    /** Los recortes no parten emojis ni etiquetas HTML. */
    @Test
    void shortensWithoutBreakingEmojisOrHtml() {
        String emoji = Views.shorten("abc📷def", 5);
        assertEquals("abc…", emoji, "No deja medio emoji (par sustituto UTF-16) antes del «…»");
        String html = "<b>Título</b>\n<i>Línea dos</i>\n<blockquote>" + "x".repeat(50) + "</blockquote>";
        String cut = Views.shortenHtml(html, 40);
        assertEquals("<b>Título</b>\n<i>Línea dos</i>\n…", cut, "Se quitan líneas completas");
        RecordingGateway.checkHtml(cut);
        RecordingGateway.checkHtml(Views.shortenHtml("<b>" + "y".repeat(80) + "</b>", 20));

        // Con varias líneas, el resultado nunca pasa del máximo (se cuentan los saltos y el «…» final).
        String lines = "aaaa\nbbbb\ncccc\ndddd";
        for (int max = 4; max < lines.length(); max++) {
            String shortened = Views.shortenHtml(lines, max);
            assertTrue(shortened.length() <= max, max + ": " + shortened);
        }
        // Un recorte como texto plano no deja una entidad a medias, que Telegram rechazaría.
        String entity = Views.shortenHtml("<b>Tráfico &amp; obras " + "z".repeat(40) + "</b>", 19);
        assertFalse(entity.contains("&a") && !entity.contains("&amp;"), entity);
        RecordingGateway.checkHtml(entity);
        assertEquals("Tráfico…", Views.shortenHtml("<b>Tráfico &amp; obras " + "z".repeat(40) + "</b>", 12));
        assertEquals("…", Views.shortenHtml("<b>&amp;" + "z".repeat(40) + "</b>", 4), "Entidad al principio");
    }

    /** Los límites son exactos: lo que cabe justo no se recorta, y el «…» cuenta. */
    @Test
    void shortensAtExactlyTheLimit() {
        assertEquals("abcde", Views.shorten("abcde", 5));
        assertEquals("abcd…", Views.shorten("abcdef", 5));
        assertEquals("…", Views.shorten("ab", 1));
        assertEquals("abc", Views.shortenHtml("abc", 3));
        assertEquals("aaaa\nbbbb\n…", Views.shortenHtml("aaaa\nbbbb\ncccc\ndddd", 11), "Cabe justo con el «\\n…»");
        assertEquals("aaaa\n…", Views.shortenHtml("aaaa\nbbbb\ncccc\ndddd", 10));
    }

    /**
     * El pie de la foto de un accidente da el sentido de la cámara también en lectura sin emojis, y un
     * comentario de varias líneas no rompe el HTML.
     */
    @Test
    void accidentCaptionsKeepTheDirectionAndValidHtml() {
        var c = camera("x", 25.3, Direction.DOWN);
        var accident = new Incident("1", "A-6", 25, 25, Direction.DOWN, c.point(), "Las Rozas", "Madrid",
                IncidentType.ACCIDENT, List.of("accident"), Severity.HIGH, NOW.minusSeconds(600), null,
                "Colisión entre dos turismos.\nCarril izquierdo cortado.", "DGT");
        String plain = new Views(Texts.ES, NOW, true).accidentCaption(accident, c, 0.3, NOW, false, false);
        assertTrue(plain.contains("· decreciente"), plain);
        String caption = es.accidentCaption(accident, c, 0.3, NOW, false, false);
        RecordingGateway.checkHtml(caption);
        assertTrue(caption.contains("Colisión entre dos turismos. Carril izquierdo cortado."), caption);
    }

    /** Los pies de foto son legibles y HTML válido. */
    @Test
    void captionsAreReadableAndValidHtml() {
        var c = camera("x", 25.3, Direction.DOWN);
        var near = List.of(incident("1", "A-6", 24, 26, IncidentType.CLOSURE, c.point()));
        String caption = es.caption(c, NOW.minusSeconds(60), near, NOW);
        RecordingGateway.checkHtml(caption);
        assertTrue(caption.contains("<b>A-6 · PK 25,3</b>"));
        assertTrue(caption.contains("⬇️ Decreciente") && !caption.contains("hacia"), "Sin destino lejano");
        assertTrue(caption.contains("Imagen de las 19:59 · hace 1 min"));
        assertEquals("A-6 · PK 25,3 · decreciente", new Views(Texts.ES, NOW, true).cameraButton(c),
                "En lectura sin emojis el sentido va en palabras");
        assertEquals("✓ 5 km", Messenger.plainLabel("✓ 5 km"), "La marca ✓ no se elimina");
        assertTrue(caption.contains("🔴 Cortes de tráfico"));
        assertTrue(caption.contains("⛔ Corte de tráfico · A-6 PK 24–26"));
        assertTrue(en.caption(c, null, List.of(), NOW).contains("No incidents within 5 km"));
        assertTrue(es.caption(c, NOW.minus(Duration.ofHours(3)), List.of(), NOW).contains("Imagen de hace 3 h"));
    }

    /** Un pie de foto de respaldo dice que es la última imagen disponible y nunca la presenta como recién consultada. */
    @Test
    void captionsSayWhenTheImageIsAFallback() {
        var c = camera("x", 25.3, Direction.DOWN);
        String withTime = es.caption(c, NOW.minusSeconds(300), true, List.of(), NOW, false);
        assertTrue(withTime.contains("última imagen disponible, de las 19:55 (hace 5 min)"), withTime);
        String noTime = es.caption(c, null, true, List.of(), NOW, false);
        assertTrue(noTime.contains("No se pudo actualizar") && !noTime.contains("consultada"), noTime);
    }

    /** Las fichas de incidencia traducen los códigos DATEX II. */
    @Test
    void incidentCardsTranslateDatexCodes() {
        var card = es.incidentCard(incident("1", "A-6", 12, 14, IncidentType.ROADWORKS, new GeoPoint(40.5, -3.8)),
                new GeoPoint(40.45, -3.75));
        RecordingGateway.checkHtml(card);
        assertTrue(card.contains("🚧 <b>Obras</b>"));
        assertTrue(card.contains("Las Rozas de Madrid (Madrid)"));
        assertTrue(card.contains("<i>Carril derecho</i>"), card);
        assertTrue(card.contains("desde hoy 08:00"));
        assertTrue(card.contains("hasta 02/12 18:00"));
        assertEquals("unmapped code", es.datex("unmappedCode"));
    }

    /** Formato de números, días de las alertas y textos en mayúsculas de las fuentes. */
    @Test
    void formatsNumbersDaysAndSentenceCase() {
        assertEquals("25,3", Texts.ES.pk(25.3));
        assertEquals("25.3", Texts.EN.pk(25.3));
        assertEquals("101,45", Texts.ES.pk(101.45));
        assertEquals("lunes a viernes", es.days("12345"));
        assertEquals("L, X, V", es.days("135"));
        assertEquals("Velocidad controlada por radar en A-6", Views.sentenceCase("VELOCIDAD CONTROLADA POR RADAR EN A-6"));
        assertEquals("1 incidencia", es.count(1, "incidents"));
        assertEquals("3 incidencias", es.count(3, "incidents"));
    }

    /**
     * Datos de Cataluña y del País Vasco: la ficha de una incidencia cita su organismo (las de la DGT no lo
     * repiten) y el pie de una cámara sin sentido publicado lo explica.
     */
    @Test
    void explainsRegionalData() {
        var sct = new Incident("s1", "AP-7", 169, 171, Direction.UNKNOWN, new GeoPoint(41.47, 1.94), "CASTELLBISBAL",
                "Barcelona", IncidentType.CONGESTION, List.of("abnormalTraffic"), Severity.UNKNOWN, null, null, "",
                "Servei Català de Trànsit");
        String card = es.incidentCard(sct, null);
        assertTrue(card.contains("Fuente: Servei Català de Trànsit"), card);
        assertTrue(card.contains("Retención"), "Código traducido: " + card);
        var dgt = incident("1", "A-6", 12, 14, IncidentType.ROADWORKS, new GeoPoint(40.5, -3.8));
        assertFalse(es.incidentCard(dgt, null).contains("Fuente:"));

        var camera = new Camera("sct-1", "C-31", 5, Direction.UNKNOWN, new GeoPoint(41.3, 2.0), "", "", "u",
                "Servei Català de Trànsit");
        assertTrue(es.caption(camera, NOW, List.of(), NOW).contains("no indica hacia qué sentido"));
        assertFalse(es.caption(camera("a", 10, Direction.UP), NOW, List.of(), NOW).contains("no indica hacia"));
        var noPk = new Camera("sct-2", "C-31", Double.NaN, Direction.UNKNOWN, new GeoPoint(41.3, 2.0), "Sitges",
                "Barcelona", "u", "Servei Català de Trànsit");
        String town = es.caption(noPk, NOW, List.of(), NOW);
        assertFalse(town.contains("no indica hacia"), "Sin PK no se habla de sentidos: " + town);
        assertTrue(town.contains("📌 Sitges") && !town.contains("Barcelona"), "Sin PK, el lugar es el destino: " + town);
    }

    /** El pie de foto muestra dos incidencias cercanas y resume el resto. */
    @Test
    void captionsSummariseMoreThanTwoIncidents() {
        var c = camera("x", 25.3, Direction.DOWN);
        var near = List.of(incident("1", "A-6", 21, 22, IncidentType.CLOSURE, c.point()),
                incident("2", "A-6", 23, 24, IncidentType.CLOSURE, c.point()),
                incident("3", "A-6", 27, 28, IncidentType.CLOSURE, c.point()));
        String caption = es.caption(c, NOW, near, NOW);
        assertTrue(caption.contains("PK 21–22") && caption.contains("PK 23–24"), caption);
        assertFalse(caption.contains("PK 27–28"), caption);
        assertTrue(caption.contains("… y 1 más"), caption);
        assertFalse(es.caption(c, NOW, near.subList(0, 2), NOW).contains("más"), "Dos caben sin resumen");
    }

    /** El español y el inglés definen exactamente los mismos textos. */
    @Test
    void bothLanguagesDefineTheSameKeys() throws Exception {
        var es = new Properties();
        var en = new Properties();
        try (var a = getClass().getResourceAsStream("/messages_es.properties");
                var b = getClass().getResourceAsStream("/messages_en.properties")) {
            es.load(new java.io.InputStreamReader(a, java.nio.charset.StandardCharsets.UTF_8));
            en.load(new java.io.InputStreamReader(b, java.nio.charset.StandardCharsets.UTF_8));
        }
        var missing = new java.util.TreeSet<>(es.stringPropertyNames());
        missing.removeAll(en.stringPropertyNames());
        missing.removeIf(k -> k.startsWith("command."));
        assertEquals(java.util.Set.of(), missing, "Claves sin traducir al inglés");
        for (String key : es.stringPropertyNames()) {
            RecordingGateway.checkHtml(es.getProperty(key).replaceAll("\\{\\d}", "x"));
        }
        for (String key : en.stringPropertyNames()) {
            RecordingGateway.checkHtml(en.getProperty(key).replaceAll("\\{\\d}", "x"));
        }
    }
}
