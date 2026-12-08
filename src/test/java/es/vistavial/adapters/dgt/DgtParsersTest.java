/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.dgt;

import static es.vistavial.TestData.resource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import es.vistavial.domain.Camera;
import es.vistavial.domain.Direction;
import es.vistavial.domain.Incident;
import es.vistavial.domain.IncidentType;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.xml.stream.XMLStreamException;
import org.junit.jupiter.api.Test;

/** Pruebas con extractos reales de las publicaciones DATEX II 3.7 de la DGT (noviembre de 2026). */
class DgtParsersTest {

    private static final Instant NOW = Instant.parse("2026-11-30T19:00:00Z");

    /**
     * Lee las cámaras con su carretera, PK, sentido, destino y provincia; descarta los dispositivos que no
     * son cámaras.
     */
    @Test
    void readsCameras() throws Exception {
        var batch = DgtParsers.cameras(resource("cameras.xml"));
        assertEquals(4, batch.rows().size());
        assertNotNull(batch.published());
        Camera first = batch.rows().getFirst();
        assertEquals("176130", first.id());
        assertEquals("A-62", first.road());
        assertEquals(25.3, first.pk(), 1e-9);
        assertEquals(Direction.DOWN, first.direction());
        assertEquals("BURGOS", first.destination());
        assertEquals("BURGOS", first.province());
        assertEquals(42.2624, first.point().lat(), 1e-9);
        assertEquals("https://etraffic.dgt.es/camarasEtraffic/176130.jpg", first.imageUrl());
        assertEquals(Direction.BOTH, batch.rows().getLast().direction());
    }

    /** Los registros de una misma situación forman una sola incidencia, con el PK inicial y final en orden. */
    @Test
    void groupsSituationRecordsIntoOneIncident() throws Exception {
        var batch = DgtParsers.incidents(resource("incidents.xml"), NOW);
        // Identificadores «situación/registro»: se buscan por situación.
        Map<String, Incident> byId = batch.rows().stream()
                .collect(Collectors.toMap(i -> i.id().split("/")[0], Function.identity()));
        assertEquals(4, batch.rows().size(), "4 situaciones, una de ellas con dos registros del mismo tramo");

        Incident works = byId.get("2816645");
        assertEquals("N-400", works.road());
        assertEquals(IncidentType.ROADWORKS, works.type());
        assertEquals(List.of("narrowLanes", "roadworks"), works.details().stream().sorted().toList());

        Incident closure = byId.get("3343801");
        assertEquals(IncidentType.CLOSURE, closure.type());
        assertEquals(0.0, closure.fromPk(), 1e-9, "El PK inicial es el del elemento «from»");
        assertEquals(2.16, closure.toPk(), 1e-9);
        assertTrue(closure.severe());

        Incident grouped = byId.get("8212884");
        assertTrue(grouped.details().containsAll(List.of("doNotUseSpecifiedLanesOrCarriageways",
                "weightRestrictionInOperation", "roadworks")));
        assertEquals(Direction.UP, grouped.direction());
        assertEquals("Haría", grouped.municipality());

        assertEquals(IncidentType.ACCIDENT, byId.get("19403469").type());
    }

    /** Solo se devuelven las incidencias vigentes en el instante indicado. */
    @Test
    void discardsIncidentsOutsideTheirValidity() throws Exception {
        var past = DgtParsers.incidents(resource("incidents.xml"), Instant.parse("2020-01-01T00:00:00Z"));
        assertTrue(past.rows().isEmpty(), "Ninguna había empezado en 2020");
    }

    /**
     * La vigencia se decide registro a registro: un registro abierto mantiene la situación aunque otro haya
     * terminado, y solo los registros vigentes aportan tramo, detalles, gravedad y horario.
     */
    @Test
    void decidesValidityPerSituationRecord() throws Exception {
        var now = Instant.parse("2026-12-01T12:00:00Z");
        Map<String, Incident> byId = DgtParsers.incidents(resource("validity.xml"), now).rows().stream()
                .collect(Collectors.toMap(Incident::id, Function.identity()));
        assertEquals(java.util.Set.of("S1/S1-b", "S3/S3-a", "S3/S3-b"), byId.keySet(),
                "S2 está suspendida, S4 aún no ha empezado y S3 afecta a dos carreteras");

        Incident open = byId.get("S1/S1-b");
        assertEquals(IncidentType.ACCIDENT, open.type(), "Solo cuenta el registro vigente (accidente), no las obras");
        assertEquals(List.of("collision"), open.details());
        assertEquals(42, open.fromPk(), 1e-9, "Tramo del registro vigente");
        assertEquals(es.vistavial.domain.Severity.MEDIUM, open.severity(), "Sin la gravedad del registro terminado");
        assertEquals(null, open.end(), "Un registro vigente sin fin deja la incidencia abierta");
        assertEquals("N-3", byId.get("S3/S3-b").road());
    }

    /** Se lee también el final del tramo (en el extracto real, unas obras en la N-400 entre los PK 37,1 y 37,3). */
    @Test
    void readsTheEndOfTheSection() throws Exception {
        var n400 = DgtParsers.incidents(resource("incidents.xml"), NOW).rows().stream()
                .filter(i -> i.road().equals("N-400")).findFirst().orElseThrow();
        assertNotNull(n400.endPoint(), "Posición del final del tramo");
        assertTrue(n400.isSegment());
        assertEquals(39.994446, n400.endPoint().lat(), 1e-6);
    }

    /** Situación sintética con los registros indicados (carretera, sentido, PK inicial y final) en la A-6. */
    private static String situation(String... records) {
        var xml = new StringBuilder("""
                <d2:payload xmlns:d2="d2" xmlns:sit="sit" xmlns:com="com" xmlns:loc="loc" xmlns:lse="lse"
                            xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:type="sit:SituationPublication">
                  <sit:situation id="S">""");
        for (String record : records) {
            String[] f = record.split(",");
            String attribute = f[0].isEmpty() ? "" : " id=\"" + f[0] + "\"";
            xml.append("""
                    <sit:situationRecord%s><sit:validity><com:validityStatus>active</com:validityStatus></sit:validity>
                      <loc:roadName>A-6</loc:roadName><loc:tpegDirection>%s</loc:tpegDirection>
                      <loc:from><loc:latitude>%s</loc:latitude><loc:longitude>-3.8</loc:longitude>
                        <lse:kilometerPoint>%s</lse:kilometerPoint></loc:from>
                      <loc:to><loc:latitude>%s</loc:latitude><loc:longitude>-3.8</loc:longitude>
                        <lse:kilometerPoint>%s</lse:kilometerPoint></loc:to>
                      <sit:roadMaintenanceType>roadworks</sit:roadMaintenanceType>
                    </sit:situationRecord>""".formatted(attribute, f[1], 40 + Double.parseDouble(f[2]) / 100, f[2],
                    40 + Double.parseDouble(f[3]) / 100, f[3]));
        }
        return xml.append("</sit:situation></d2:payload>").toString();
    }

    /** Interpreta un parte sintético en el instante de referencia de las pruebas. */
    private static List<Incident> parse(String xml) throws Exception {
        return DgtParsers.incidents(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                Instant.parse("2026-12-01T12:00:00Z")).rows();
    }

    /**
     * Dos tramos de la misma carretera muy separados son dos incidencias, cada una con su ubicación; los que
     * se tocan forman una sola; los sentidos opuestos van aparte; y el identificador no depende del orden del
     * XML ni de que aparezcan tramos hermanos.
     */
    @Test
    void keepsEachSectionOfASituationWithItsOwnLocation() throws Exception {
        var apart = parse(situation("1,positive,10,11", "2,positive,80,81"));
        assertEquals(List.of("S/1", "S/2"), apart.stream().map(Incident::id).sorted().toList());
        assertEquals(10, apart.stream().filter(i -> i.id().equals("S/1")).findFirst().orElseThrow().lowPk(), 1e-9);
        assertEquals(80, apart.stream().filter(i -> i.id().equals("S/2")).findFirst().orElseThrow().lowPk(), 1e-9);
        assertTrue(apart.stream().noneMatch(i -> i.affects("A6", 45, 45, 0)), "El hueco 11–80 no se da por afectado");

        var touching = parse(situation("7,positive,10,12", "5,positive,12.5,14"));
        assertEquals(1, touching.size(), "Tramos casi contiguos: una incidencia");
        assertEquals("S/5", touching.getFirst().id(), "Identificada por el registro de menor identificador");
        assertEquals(10, touching.getFirst().lowPk(), 1e-9);
        assertEquals(14, touching.getFirst().highPk(), 1e-9);

        assertEquals(2, parse(situation("1,positive,10,11", "2,negative,10,11")).size(), "Sentidos opuestos aparte");
        assertEquals(List.of("S/1", "S/2"), parse(situation("2,positive,80,81", "1,positive,10,11")).stream()
                .map(Incident::id).sorted().toList(), "Mismo resultado con el XML en orden inverso");
        assertEquals(List.of("S/1"), parse(situation("1,positive,10,11")).stream().map(Incident::id).toList(),
                "El tramo conserva su identificador cuando desaparece su hermano");
    }

    /**
     * Los tramos que no publican identificador de registro tienen una identidad propia (carretera, sentido y
     * PK) que no comparten entre sí ni cambia al reordenar el documento o al aparecer y desaparecer tramos
     * hermanos.
     */
    @Test
    void identifiesSectionsWithoutRecordIds() throws Exception {
        var two = parse(situation(",positive,10,11", ",positive,80,81")).stream().map(Incident::id).sorted().toList();
        assertEquals(List.of("S/A6:UP:10.0", "S/A6:UP:80.0"), two, "Dos tramos sin identificador: dos claves");
        assertEquals(two, parse(situation(",positive,80,81", ",positive,10,11")).stream().map(Incident::id)
                .sorted().toList(), "El orden del XML no cambia las claves");
        assertEquals(List.of("S/A6:UP:80.0"), parse(situation(",positive,80,81")).stream().map(Incident::id).toList(),
                "Sin su hermano, el tramo conserva su clave");
        assertEquals(List.of("S/A6:DOWN:10.0", "S/A6:UP:10.0"),
                parse(situation(",positive,10,11", ",negative,10,11")).stream().map(Incident::id).sorted().toList(),
                "Sentidos opuestos en el mismo PK: claves distintas");
    }

    /** Un parte en el que ninguna situación está vigente es válido: devuelve cero incidencias, no un error. */
    @Test
    void acceptsAReportWithoutCurrentIncidents() throws Exception {
        String xml = """
                <d2:payload xmlns:d2="d2" xmlns:sit="sit" xmlns:com="com" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                            xsi:type="sit:SituationPublication">
                  <sit:situation id="X"><sit:situationRecord id="X-1">
                    <sit:validity><com:validityStatus>suspended</com:validityStatus></sit:validity>
                  </sit:situationRecord></sit:situation>
                </d2:payload>""";
        var batch = DgtParsers.incidents(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                Instant.parse("2026-12-01T12:00:00Z"));
        assertTrue(batch.rows().isEmpty());
    }

    /** Un catálogo de cámaras que llega vacío no sustituye al anterior. */
    @Test
    void rejectsACameraCatalogThatSuddenlyEmpties() {
        TrafficFeeds.requirePlausible("cameras", 0, 0);
        TrafficFeeds.requirePlausible("cameras", 1982, 1950);
        assertThrows(IllegalStateException.class, () -> TrafficFeeds.requirePlausible("cameras", 1982, 0));
    }

    /** Lee la ubicación de los paneles y sus mensajes. */
    @Test
    void readsPanelsAndTheirMessages() throws Exception {
        var panels = DgtParsers.panels(resource("vms_devices.xml"));
        assertEquals(2, panels.rows().size());
        assertEquals("A-54", panels.rows().getFirst().road());
        var messages = DgtParsers.panelMessages(resource("vms.xml"));
        var withText = messages.rows().stream().filter(m -> !m.text().isEmpty()).toList();
        assertEquals(1, withText.size());
        assertEquals("61441", withText.getFirst().id());
        assertEquals("VELOCIDAD CONTROLADA POR RADAR", withText.getFirst().text());
    }

    /** Lee las cámaras del Servei Català de Trànsit (GML) y de Vitoria-Gasteiz (GeoJSON). */
    @Test
    void readsOptionalRegionalSources() throws Exception {
        var sct = RegionalParsers.sct(resource("sct.xml")).rows();
        assertEquals(2, sct.size());
        assertEquals("C-58", sct.getFirst().road());
        assertEquals(41.46672443, sct.getFirst().point().lat(), 1e-9);
        assertEquals(1.82, sct.getFirst().pk(), 1e-9);
        assertEquals("https://mct.gencat.cat/mct2bo/RenderService?sctidcam=nc85.gif", sct.getFirst().imageUrl(),
                "Ese servidor ya solo atiende por HTTPS");
        assertEquals("sct-" + java.util.UUID.nameUUIDFromBytes(
                "http://mct.gencat.cat/mct2bo/RenderService?sctidcam=nc85.gif".getBytes(StandardCharsets.UTF_8))
                .toString().substring(0, 13), sct.getFirst().id(), "Mismo identificador que antes: favoritos intactos");
        assertEquals("https://emap.terrassa.cat/it_terrassa/cam01.jpeg?a=1",
                RegionalParsers.sctImage("https://emap.terrassa.cat/it_terrassa/cam01.jpeg?a=1 \r\n"));
        var vitoria = RegionalParsers.vitoria(resource("vitoria.json")).rows();
        assertEquals("Aguirrelanda-Portal de Arriaga", vitoria.getFirst().destination());
    }

    /** Un documento que no es la publicación esperada se rechaza. */
    @Test
    void rejectsDocumentsOfAnotherType() {
        var other = new ByteArrayInputStream("<payload><device id='1'/></payload>".getBytes(StandardCharsets.UTF_8));
        assertThrows(XMLStreamException.class, () -> DgtParsers.cameras(other));
    }

    /** Los códigos DATEX II se clasifican en la categoría de mayor impacto. */
    @Test
    void classifiesDatexCodes() {
        assertEquals(IncidentType.CLOSURE, DatexVocabulary.classify(List.of("roadworks", "carriagewayClosures")));
        assertEquals(IncidentType.CONGESTION, DatexVocabulary.classify(List.of("slowTraffic")));
        assertEquals(IncidentType.WINTER, DatexVocabulary.classify(List.of("snowChainsMandatory")));
        assertEquals(IncidentType.WEATHER, DatexVocabulary.classify(List.of("fog")));
        assertEquals(IncidentType.VEHICLE, DatexVocabulary.classify(List.of("vehicleStuck")));
        assertEquals(IncidentType.RESTRICTION, DatexVocabulary.classify(List.of("laneClosures", "rightLane")));
        assertEquals(IncidentType.OTHER, DatexVocabulary.classify(List.of()));
    }
}
