/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.dgt;

import static es.vistavial.TestData.resource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import es.vistavial.application.CameraCatalog;
import es.vistavial.domain.Camera;
import es.vistavial.domain.Direction;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.domain.IncidentType;
import es.vistavial.domain.Severity;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Cámaras e incidencias de Cataluña y del País Vasco, con extractos reales de sus publicaciones. */
class RegionalSourcesTest {

    private static final Instant NOW = Instant.parse("2026-12-03T22:00:00Z");

    /** Incidencias de un extracto, por carretera. */
    private static Map<String, Incident> byRoad(List<Incident> incidents) {
        return incidents.stream().collect(Collectors.toMap(Incident::road, Function.identity(), (a, b) -> a));
    }

    /**
     * Gobierno Vasco: accidente con posición, obras con tramo y coordenadas en ambos extremos, obras
     * publicadas solo con carretera y PK, vehículo averiado y una prueba deportiva que aún no ha empezado (no
     * se incluye).
     */
    @Test
    void readsBasqueIncidents() throws Exception {
        var incidents = RegionalIncidents.parse(resource("euskadi_incidents.xml"), NOW,
                RegionalIncidents.EUSKADI_SOURCE, true).rows();
        assertEquals(4, incidents.size(), "La prueba deportiva del día 13 aún no está vigente");
        var accident = incidents.stream().filter(i -> i.type() == IncidentType.ACCIDENT).findFirst().orElseThrow();
        assertEquals("A-132", accident.road());
        assertEquals(20, accident.fromPk(), 1e-9);
        assertEquals(new GeoPoint(42.7716, -2.4912), accident.point());
        assertEquals("Arraia-Maeztu", accident.municipality());
        assertEquals("Araba/Álava", accident.province(), "Nombre oficial de la provincia");
        assertEquals(Severity.UNKNOWN, accident.severity(), "La fuente no publica la gravedad");
        assertEquals("Gobierno Vasco", accident.source());

        var works = byRoad(incidents).get("GI-631");
        assertEquals(IncidentType.ROADWORKS, works.type());
        assertEquals(22.95, works.lowPk(), 1e-9);
        assertEquals(24.4, works.highPk(), 1e-9);
        assertEquals(Direction.UP, works.direction(), "El Gobierno Vasco publica el sentido respecto al PK");
        assertTrue(works.isSegment(), "Tramo con coordenadas en sus dos extremos");
        assertTrue(works.comment().startsWith("PROYECTO DE MEJORA"));
        assertNotNull(works.end());

        var withoutPosition = incidents.stream().filter(i -> i.road().equals("A-8") && i.type() == IncidentType.ROADWORKS)
                .findFirst().orElseThrow();
        assertNull(withoutPosition.point(), "Publicada solo con carretera y PK");
        assertEquals(111, withoutPosition.lowPk(), 1e-9);
        assertEquals(113, withoutPosition.highPk(), 1e-9);
        assertTrue(incidents.stream().anyMatch(i -> i.type() == IncidentType.VEHICLE));
    }

    /**
     * Servei Català de Trànsit: una retención (tipo de registro sin código propio), unas obras con la calzada
     * cortada y unas obras sin coordenadas.
     * Su sentido es un punto cardinal: no se afirma que afecte a los dos.
     */
    @Test
    void readsCatalanIncidents() throws Exception {
        var incidents = byRoad(RegionalIncidents.parse(resource("sct_incidents.xml"), NOW,
                RegionalIncidents.SCT_SOURCE, false).rows());
        assertEquals(3, incidents.size());
        var queue = incidents.get("AP-7");
        assertEquals(IncidentType.CONGESTION, queue.type());
        assertEquals(List.of("abnormalTraffic"), queue.details());
        assertEquals(Direction.UNKNOWN, queue.direction(), "«northBound» no dice si el PK crece o decrece");
        assertEquals(169, queue.lowPk(), 1e-9);
        assertEquals(171, queue.highPk(), 1e-9);
        assertEquals("Barcelona", queue.province());

        var closed = incidents.get("A-2");
        assertEquals(IncidentType.CLOSURE, closed.type(), "Circulación imposible: corte");
        assertEquals("roadClosed", closed.details().getFirst());
        assertNull(incidents.get("GIP-5101").point());
        assertEquals(IncidentType.ROADWORKS, incidents.get("GIP-5101").type());
    }

    /** Un documento que no es una publicación de situaciones es un error (se conserva el parte anterior). */
    @Test
    void rejectsOtherDocuments() {
        var xml = new ByteArrayInputStream("<html><body>Mantenimiento</body></html>".getBytes(StandardCharsets.UTF_8));
        assertThrows(Exception.class, () -> RegionalIncidents.parse(xml, NOW, "x", true));
    }

    /**
     * Catálogo de Euskadi en dos páginas: se convierten las coordenadas UTM, se corrige el dominio antiguo de
     * las imágenes del Gobierno Vasco y se omiten las cámaras sin imagen, con ruta relativa, de servidores
     * que no sirven imágenes (Bilbao, Vitoria-Gasteiz) y las repetidas por otro organismo.
     */
    @Test
    void readsBasqueCameras() throws Exception {
        var opened = new java.util.ArrayList<Integer>();
        var cameras = RegionalParsers.euskadi(page -> {
            opened.add(page);
            return resource("euskadi_cameras_" + page + ".json");
        }).rows();
        assertEquals(List.of(1, 2), opened, "Lee todas las páginas que anuncia la fuente");
        assertEquals(2, cameras.size(), cameras.toString());

        Camera bizkaia = cameras.getFirst();
        assertEquals("BI-637", bizkaia.road());
        assertEquals(8.5, bizkaia.pk(), 1e-9, "«008+500»");
        assertEquals(43.3048, bizkaia.point().lat(), 1e-4, "UTM convertida a grados");
        assertEquals(-2.9608, bizkaia.point().lon(), 1e-4);
        assertEquals(Direction.UNKNOWN, bizkaia.direction());
        assertEquals("Diputación Foral de Bizkaia", bizkaia.source());
        assertEquals("Cámara DOMO nudo Kukularra", bizkaia.destination(), "Sin el prefijo «CCTV 300 -»");

        Camera basque = cameras.get(1);
        assertEquals("https://apps.trafikoa.euskadi.eus/static/files/tr/camaras/819.jpg", basque.imageUrl());
        assertEquals("Gobierno Vasco", basque.source());
        assertEquals("A-8", basque.road());
        assertTrue(basque.id().startsWith("eus-"));
        assertEquals(basque.id(), RegionalParsers.euskadi(page -> resource("euskadi_cameras_" + page + ".json"))
                .rows().get(1).id(), "Identificador estable entre recargas (favoritos)");
    }

    /** Un catálogo sin ninguna cámara utilizable es un error: se conserva el anterior. */
    @Test
    void rejectsAnEmptyBasqueCatalogue() {
        String json = "{\"totalPages\":1,\"cameras\":[{\"cameraId\":\"1\",\"sourceId\":\"5\",\"latitude\":\"43.2\","
                + "\"longitude\":\"-2.9\",\"urlImage\":\"https://www.bilbao.eus/x.jpg\"}]}";
        assertThrows(IOException.class, () -> RegionalParsers.euskadi(
                page -> new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8))));
    }

    /** Conversión UTM (huso 30, ETRS89) con un par publicado por el Gobierno Vasco en ambos formatos. */
    @Test
    void convertsUtmCoordinates() {
        GeoPoint p = RegionalParsers.utm(30, 488646.1852153114, 4798913.92459496);
        assertEquals(43.34299, p.lat(), 1e-6);
        assertEquals(-3.140078, p.lon(), 1e-6);
        // Lejos del meridiano central pesan los términos de orden alto.
        // Referencia: series de Krüger (Karney, 2011).
        GeoPoint west = RegionalParsers.utm(30, 230_000, 4_800_000);
        assertEquals(43.304385288, west.lat(), 1e-7);
        assertEquals(-6.328910539, west.lon(), 1e-7);
        GeoPoint east = RegionalParsers.utm(30, 760_000, 4_700_000);
        assertEquals(42.408765613, east.lat(), 1e-7);
        assertEquals(0.159584073, east.lon(), 1e-7);
        assertEquals(new GeoPoint(43.2, -2.9), RegionalParsers.euskadiPoint(43.2, -2.9), "Ya en grados");
        assertNull(RegionalParsers.euskadiPoint(0, 0));
        assertNull(RegionalParsers.euskadiPoint(Double.NaN, 1));
    }

    /** PK y nombres de carretera de las fuentes autonómicas con el formato de la DGT. */
    @Test
    void normalisesRoadsAndKilometrePoints() {
        assertEquals(16.5, RegionalParsers.euskadiPk("016+500"), 1e-9);
        assertEquals(91, RegionalParsers.euskadiPk("91.000"), 1e-9);
        assertTrue(Double.isNaN(RegionalParsers.euskadiPk("")));
        assertEquals("N-637", RegionalParsers.regionalRoad("N - 637"));
        assertEquals("A-8", RegionalParsers.regionalRoad("A8"));
        assertEquals("N-I", RegionalParsers.regionalRoad("N-1"), "Radiales en romanos, como la DGT");
        assertEquals("N-102", RegionalParsers.regionalRoad("N-102"));
        assertEquals("AP-8-121-E", RegionalParsers.regionalRoad("AP-8-121-E"));
        assertEquals("https://apps.trafikoa.euskadi.eus/static/files/tr/camaras/807.jpg",
                RegionalParsers.euskadiImage("http://www.trafikoa.net/static/files/tr/camaras/807.jpg"));
        assertNull(RegionalParsers.euskadiImage("/imagenes/trafico/x.jpg"));
        assertNull(RegionalParsers.euskadiImage("https://www.vitoria-gasteiz.org/c11-01w/cameras?action=get&id=CAM30"));
    }

    /** Incidencia autonómica de prueba. */
    private static Incident regional(String road, double from, double to, IncidentType type, GeoPoint point) {
        return new Incident(road + from, road, from, to, Direction.UNKNOWN, point, "", "", type, List.of("roadworks"),
                Severity.UNKNOWN, null, null, "", RegionalIncidents.EUSKADI_SOURCE);
    }

    /**
     * Parte combinado: las incidencias autonómicas que repiten una de la DGT se descartan, y las que no
     * tienen coordenadas se sitúan junto a la cámara de su carretera con el PK más próximo (si está cerca).
     */
    @Test
    void combinesRegionalIncidentsWithTheDgtOnes() {
        var dgt = new Incident("d1", "AP-7", 100, 102, Direction.UP, new GeoPoint(41.5, 2.0), "", "Barcelona",
                IncidentType.ROADWORKS, List.of("roadworks"), Severity.LOW, null, null, "", "DGT");
        var repeated = regional("AP-7", 101.5, 103, IncidentType.ROADWORKS, new GeoPoint(41.5, 2.0));
        var otherType = regional("AP-7", 101, 101, IncidentType.ACCIDENT, new GeoPoint(41.5, 2.0));
        var near = regional("A-8", 108, 108, IncidentType.VEHICLE, null);
        var far = regional("A-8", 150, 150, IncidentType.VEHICLE, null);
        var camera = new Camera("eus-1", "A-8", 107, Direction.UNKNOWN, new GeoPoint(43.2, -2.7), "", "", "u",
                "Gobierno Vasco");
        var all = TrafficFeeds.merge(List.of(dgt), List.of(repeated, otherType, near, far),
                new CameraCatalog(List.of(camera))).all();

        assertEquals(4, all.size(), "Se descarta solo la que repite la de la DGT");
        assertSame(dgt, all.getFirst());
        assertTrue(all.contains(otherType), "Otra categoría en el mismo tramo es otra incidencia");
        var located = all.stream().filter(i -> i.road().equals("A-8") && i.fromPk() == 108).findFirst().orElseThrow();
        assertEquals(camera.point(), located.point(), "Situada junto a la cámara del PK 107");
        var unlocated = all.stream().filter(i -> i.fromPk() == 150).findFirst().orElseThrow();
        assertNull(unlocated.point(), "Ninguna cámara cerca: se encuentra por carretera y PK");
        assertFalse(TrafficFeeds.sameIncident(dgt, regional("AP-7", 110, 111, IncidentType.ROADWORKS, null)));
    }

    /** Incidencia de prueba con sentido y fuente. */
    private static Incident directed(String id, double pk, Direction direction, String source) {
        return new Incident(id, "A-8", pk, pk, direction, new GeoPoint(43.3, -2.9), "", "", IncidentType.ACCIDENT,
                List.of("accident"), Severity.UNKNOWN, null, null, "", source);
    }

    /**
     * Fusión con la DGT: un accidente en el sentido contrario es otro accidente; si alguno de los dos no
     * indica sentido, o coinciden, es la misma incidencia publicada dos veces.
     */
    @Test
    void keepsIncidentsInOppositeDirections() {
        var dgt = directed("d", 20, Direction.UP, "DGT");
        var opposite = directed("e1", 20, Direction.DOWN, RegionalIncidents.EUSKADI_SOURCE);
        var same = directed("e2", 20.3, Direction.UP, RegionalIncidents.EUSKADI_SOURCE);
        var unknown = directed("e3", 20, Direction.UNKNOWN, RegionalIncidents.SCT_SOURCE);
        assertFalse(TrafficFeeds.sameIncident(dgt, opposite));
        assertTrue(TrafficFeeds.sameIncident(dgt, same), "Republicación del mismo accidente");
        assertTrue(TrafficFeeds.sameIncident(dgt, unknown), "Sin sentido no hay contradicción");
        var all = TrafficFeeds.merge(List.of(dgt), List.of(opposite, same), new CameraCatalog(List.of())).all();
        assertEquals(List.of(dgt, opposite), all);
    }

    /**
     * Una incidencia de la DGT caducada que repite una autonómica vigente no la oculta para los avisos: con
     * el parte de la DGT actual cuenta la versión de la DGT; caducado, la autonómica.
     * Las dos constan como la misma incidencia.
     */
    @Test
    void usesTheRegionalCopyWhenTheDgtReportIsStale() {
        var feeds = new TrafficFeeds(new HttpFetcher(), new java.util.Properties());
        var dgt = directed("d", 20, Direction.UP, "DGT");
        var basque = directed("e", 20.2, Direction.UP, RegionalIncidents.EUSKADI_SOURCE);
        var maxAge = java.time.Duration.ofMinutes(15);
        Instant now = Instant.now();

        feeds.replaceDgtIncidents(List.of(dgt), now.minusSeconds(7200));
        long before = feeds.incidentsRevision();
        feeds.replaceRegionalIncidents(es.vistavial.ports.TrafficSource.EUSKADI_INCIDENTS, List.of(basque), now);
        assertEquals(List.of(dgt), feeds.incidents(), "En el parte se muestra una sola, la de la DGT");
        assertTrue(feeds.incidentsRevision() > before, "La copia autonómica cuenta como cambio para los avisos");
        assertEquals(List.of(basque), feeds.currentIncidents(now, maxAge), "DGT caducada: se avisa con la vasca");
        assertEquals(java.util.Set.of("e"), feeds.sameAs(dgt));
        assertEquals(java.util.Set.of("d"), feeds.sameAs(basque));

        feeds.replaceDgtIncidents(List.of(dgt), now); // La DGT se recupera.
        assertEquals(List.of(dgt), feeds.currentIncidents(now, maxAge));
    }

    /**
     * Antigüedad de los datos autonómicos: para decidir si están al día cuenta cuándo se leyeron; para
     * mostrarla, la fecha de su documento, aunque se acabe de descargar.
     */
    @Test
    void showsWhenRegionalDataWasPublished() {
        var feeds = new TrafficFeeds(new HttpFetcher(), new java.util.Properties());
        Instant published = Instant.now().minusSeconds(3600);
        var basque = directed("e", 20, Direction.UP, RegionalIncidents.EUSKADI_SOURCE);
        feeds.replaceRegionalIncidents(es.vistavial.ports.TrafficSource.EUSKADI_INCIDENTS, List.of(basque), published);
        var region = es.vistavial.domain.Region.BASQUE_COUNTRY;
        assertTrue(feeds.incidentsUpdated(region).isAfter(published), "Leída ahora");
        assertEquals(published, feeds.incidentsPublished(region), "Publicada hace una hora");
        assertEquals(published, feeds.incidentPublished(basque));
        assertNull(feeds.incidentsPublished(es.vistavial.domain.Region.CATALONIA), "Sin datos del SCT");
    }

    /**
     * Repetidos dentro de una fuente autonómica: sin PK, dos incidencias en sitios distintos no se confunden;
     * sin PK ni posición, cada registro se conserva; el mismo registro publicado dos veces sí se cuenta una
     * vez.
     */
    @Test
    void keepsDistinctRegionalIncidentsWithoutKilometrePoint() {
        Function<GeoPoint, Incident> at = p -> new Incident("s" + p, "A-1", Double.NaN, Double.NaN,
                Direction.UNKNOWN, p, "", "", IncidentType.ACCIDENT, List.of("accident"), Severity.UNKNOWN, null, null,
                "", RegionalIncidents.EUSKADI_SOURCE);
        var south = at.apply(new GeoPoint(42.8, -2.7));
        var north = at.apply(new GeoPoint(43.3, -2.7));
        assertFalse(RegionalIncidents.duplicateKey(south).equals(RegionalIncidents.duplicateKey(north)));
        var southAgain = new Incident("otra", "A-1", Double.NaN, Double.NaN, Direction.UNKNOWN,
                new GeoPoint(42.8, -2.7), "", "", IncidentType.ACCIDENT, List.of("accident"), Severity.UNKNOWN, null,
                null, "", RegionalIncidents.EUSKADI_SOURCE);
        assertEquals(RegionalIncidents.duplicateKey(south), RegionalIncidents.duplicateKey(southAgain),
                "Misma posición, carretera y códigos: repetida");
        var nowhere1 = at.apply(null);
        var nowhere2 = new Incident("s2", "A-1", Double.NaN, Double.NaN, Direction.UNKNOWN, null, "", "",
                IncidentType.ACCIDENT, List.of("accident"), Severity.UNKNOWN, null, null, "",
                RegionalIncidents.EUSKADI_SOURCE);
        assertFalse(RegionalIncidents.duplicateKey(nowhere1).equals(RegionalIncidents.duplicateKey(nowhere2)),
                "Sin PK ni posición no se puede saber si son la misma: se conservan ambas");
    }

    /** Una entrada del catálogo GML del Servei Català de Trànsit. */
    private static String sctEntry(String lonLat, String road, String town, String pk, String link, String font) {
        return "<gml:featureMember><cite:cameres><cite:geom><gml:Point><gml:coordinates>" + lonLat
                + "</gml:coordinates></gml:Point></cite:geom><cite:carretera>" + road + "</cite:carretera>"
                + "<cite:municipi>" + town + "</cite:municipi>" + (pk.isEmpty() ? "" : "<cite:pk>" + pk + "</cite:pk>")
                + "<cite:link>" + link + "</cite:link><cite:font>" + font + "</cite:font></cite:cameres>"
                + "</gml:featureMember>";
    }

    /**
     * El catálogo del SCT incluye cámaras de otros organismos: cada una cita el suyo.
     * La de Andorra trae una descripción compuesta (carretera, PK y lugar) y la urbana de Terrassa se agrupa
     * por municipio.
     */
    @Test
    void namesCamerasOfOtherOrganisationsInTheCatalanCatalogue() throws Exception {
        String xml = "<wfs:FeatureCollection xmlns:wfs=\"http://www.opengis.net/wfs\" "
                + "xmlns:gml=\"http://www.opengis.net/gml\" xmlns:cite=\"http://www.opengeospatial.net/cite\">"
                + sctEntry("1.55929582,42.5217551", "CG2 / PK 2+871 (La Bartra) / 1.175 metres", "Andorra", "3.00",
                        "https://imgs.mobilitat.ad/prod/Bartra.gif", "Andorra")
                + sctEntry("2.00746247,41.5569824", "Pl Dore", "Terrassa", "",
                        "https://emap.terrassa.cat/it_terrassa/cam01.jpeg?a=1 &#13;\n", "Terrassa")
                + sctEntry("2.17446844,41.46672443", "C-58", "MONTCADA I REIXAC", "1.82",
                        "http://mct.gencat.cat/mct2bo/RenderService?sctidcam=nc85.gif", "SCT")
                + "</wfs:FeatureCollection>";
        var cameras = RegionalParsers.sct(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))).rows();
        assertEquals(3, cameras.size());
        var andorra = cameras.get(0);
        assertEquals("CG-2", andorra.road());
        assertEquals(2.871, andorra.pk(), 1e-9);
        assertEquals("La Bartra", andorra.destination());
        assertEquals("Govern d'Andorra", andorra.source());
        var terrassa = cameras.get(1);
        assertEquals("Terrassa", terrassa.road(), "Urbana: se agrupa por municipio");
        assertEquals("Pl Dore", terrassa.destination());
        assertEquals("Ajuntament de Terrassa", terrassa.source());
        assertEquals("https://emap.terrassa.cat/it_terrassa/cam01.jpeg?a=1", terrassa.imageUrl());
        assertEquals("Servei Català de Trànsit", cameras.get(2).source());
        assertEquals("C-58", cameras.get(2).road());
    }

    /** El identificador de una cámara del SCT no cambia si su catálogo pasa a publicar el enlace con HTTPS. */
    @Test
    void keepsCatalanCameraIdsAcrossSchemes() {
        String http = "http://mct.gencat.cat/mct2bo/RenderService?sctidcam=nc85.gif";
        String https = "https://mct.gencat.cat/mct2bo/RenderService?sctidcam=nc85.gif";
        assertEquals(RegionalParsers.sctId(http), RegionalParsers.sctId(https));
        assertEquals(https, RegionalParsers.sctImage(http));
        assertEquals(https, RegionalParsers.sctImage(https));
    }

    /**
     * Caducidad de las incidencias autonómicas: sin contacto correcto durante 30 minutos, o con un documento
     * de más de 2 horas aunque se siga descargando sin errores.
     */
    @Test
    void expiresStaleRegionalIncidents() {
        assertFalse(new TrafficFeeds.RegionalPart(List.of(), NOW.minusSeconds(60), NOW.minusSeconds(900)).expired(NOW),
                "Leído hace un minuto, documento de hace 15 (el retraso normal del NAP)");
        assertTrue(new TrafficFeeds.RegionalPart(List.of(), NOW.minusSeconds(31 * 60), null).expired(NOW),
                "31 minutos sin poder actualizarse");
        assertTrue(new TrafficFeeds.RegionalPart(List.of(), NOW, NOW.minusSeconds(3 * 3600)).expired(NOW),
                "Se descarga bien, pero es el mismo parte viejo");
        assertFalse(new TrafficFeeds.RegionalPart(List.of(), NOW, null).expired(NOW), "Sin fecha de publicación");
    }

    /** Una página del catálogo de Euskadi, con sus metadatos de paginación. */
    private static ByteArrayInputStream euskadiPage(int current, int pages, int items, String... images) {
        var cameras = new StringBuilder();
        for (String image : images) {
            cameras.append(cameras.isEmpty() ? "" : ",").append("{\"cameraId\":\"1\",\"sourceId\":\"1\",")
                    .append("\"cameraName\":\"Cámara\",\"road\":\"A-8\",\"kilometer\":\"010+000\",")
                    .append("\"latitude\":\"43.2\",\"longitude\":\"-2.9\",\"urlImage\":\"").append(image).append("\"}");
        }
        String json = "{\"totalItems\":" + items + ",\"totalPages\":" + pages + ",\"currentPage\":" + current
                + ",\"cameras\":[" + cameras + "]}";
        return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Un catálogo de Euskadi incompleto se rechaza entero (se conserva el anterior): más páginas que el
     * límite, una página que dice ser otra o menos elementos de los anunciados.
     * Una última página cuyas cámaras se descartan todas (sin imagen utilizable) no es un catálogo
     * incompleto.
     */
    @Test
    void rejectsIncompleteBasqueCatalogues() throws Exception {
        int pages = RegionalParsers.EUSKADI_MAX_PAGES + 1;
        assertThrows(IOException.class, () -> RegionalParsers.euskadi(
                page -> euskadiPage(page, pages, pages, "https://example.test/" + page + ".jpg")));
        assertThrows(IOException.class, () -> RegionalParsers.euskadi(
                page -> euskadiPage(1, 2, 2, "https://example.test/" + page + ".jpg")), "Página repetida");
        assertThrows(IOException.class, () -> RegionalParsers.euskadi(
                page -> euskadiPage(page, 2, 5, "https://example.test/" + page + ".jpg")), "Faltan elementos");
        var cameras = RegionalParsers.euskadi(page -> page == 1
                ? euskadiPage(1, 2, 3, "https://example.test/1.jpg", "https://example.test/2.jpg")
                : euskadiPage(2, 2, 3, "https://www.bilbao.eus/sin-imagen.jpg")).rows();
        assertEquals(2, cameras.size(), "Elementos recibidos (3) y cámaras utilizables (2) son cosas distintas");
        assertThrows(IOException.class, () -> RegionalParsers.euskadi(page -> page == 1
                ? euskadiPage(1, 3, 3, "https://example.test/1.jpg")
                : euskadiPage(page, 2, -1, "https://example.test/" + page + ".jpg")),
                "La segunda página contradice a la primera (el catálogo cambió durante la descarga)");
        assertThrows(IOException.class, () -> RegionalParsers.euskadi(page -> page == 1
                ? euskadiPage(1, 2, 2, "https://example.test/1.jpg")
                : euskadiPage(2, 2, 3, "https://example.test/2.jpg")), "Otro número de elementos");
    }

    /**
     * Un registro autonómico sin identificador recibe uno calculado con sus datos, no con su posición en la
     * situación: no cambia si la fuente reordena los registros o añade otro.
     */
    @Test
    void givesStableIdsToRecordsWithoutOne() {
        var south = new GeoPoint(42.8, -2.7);
        var north = new GeoPoint(43.3, -2.7);
        var start = Instant.parse("2026-12-04T08:00:00Z");
        String a = RegionalIncidents.fallbackId("A-1", 10, 10, south, Direction.UNKNOWN, List.of("accident"), start);
        assertEquals(a, RegionalIncidents.fallbackId("A1", 10, 10, south, Direction.UNKNOWN, List.of("accident"),
                start), "Los mismos datos dan el mismo identificador");
        assertFalse(a.equals(RegionalIncidents.fallbackId("A-1", 10, 10, north, Direction.UNKNOWN,
                List.of("accident"), start)), "Otro lugar, otro identificador");
        assertTrue(a.matches("h[0-9a-f]{8}"));
    }

    /**
     * Confianza TLS: se añade la raíz de Izenpe (servidores del Gobierno Vasco), comprobada por su huella,
     * sin perder ninguna de las autoridades de Java.
     */
    @Test
    void trustsTheBasqueCertificateAuthorityToo() throws Exception {
        var root = ExtraTrust.certificate("/certs/izenpe.pem");
        String sha256 = java.util.HexFormat.ofDelimiter(":").withUpperCase()
                .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(root.getEncoded()));
        assertEquals("25:30:CC:8E:98:32:15:02:BA:D9:6F:9B:1F:BA:1B:09:9E:2D:29:9E:0F:45:48:BB:91:4F:36:3B:C0:D4:53:1F",
                sha256);
        var defaults = javax.net.ssl.TrustManagerFactory.getInstance(
                javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
        defaults.init((java.security.KeyStore) null);
        int javaRoots = ((javax.net.ssl.X509TrustManager) defaults.getTrustManagers()[0]).getAcceptedIssuers().length;
        var issuers = List.of(ExtraTrust.trustManager().getAcceptedIssuers());
        assertEquals(javaRoots + 1, issuers.size());
        assertTrue(issuers.contains(root));
        assertNotNull(ExtraTrust.context());
    }
}
