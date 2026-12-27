/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.dgt;

import static es.vistavial.TestData.resource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import es.vistavial.domain.Direction;
import es.vistavial.domain.Incident;
import es.vistavial.domain.IncidentType;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Incidencias leídas directamente de Cataluña y del País Vasco, con extractos reales del 27-12-2026. */
class LiveIncidentsTest {

    /** Poco después de descargar los extractos. */
    private static final Instant NOW = Instant.parse("2026-12-27T17:20:00Z");

    /** La única incidencia de la carretera. */
    private static Incident on(List<Incident> incidents, String road) {
        var found = incidents.stream().filter(i -> i.road().equals(road)).toList();
        assertEquals(1, found.size(), road + ": " + found);
        return found.getFirst();
    }

    /** Contenido de un texto. */
    private static InputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    /** Página vasca con una sola incidencia, en la fecha indicada. */
    private static InputStream page(String road, String updated) {
        return stream("var listaRecursos = JSON.parse('[{\"tip_Inci_Es\":\"Accidente\",\"causa_Inci_Es\":\"Alcance\","
                + "\"cod_Car\":\"" + road + "\",\"pk_Ini\":\"8.0\",\"sentido\":\"L\\'Hospital\",\"fech_Ult_Act\":\""
                + updated + "\",\"municipio\":\"Bilbao\",\"afeccion\":\"FLU\",\"retenciones\":\"\","
                + "\"latitud\":\"43.26\",\"longitud\":\"-2.93\"}]');");
    }

    /** Cataluña: tipo, tramo, sentido respecto al PK, posición y provincia de cada clase de incidencia. */
    @Test
    void readsCatalanIncidents() throws Exception {
        var batch = LiveIncidents.catalan(resource("sct_live.xml"), NOW);
        assertEquals(NOW, batch.published());
        assertEquals(7, batch.rows().size());

        var queue = on(batch.rows(), "B-10");
        assertEquals(IncidentType.CONGESTION, queue.type());
        assertEquals(14, queue.lowPk(), 1e-9);
        assertEquals(16, queue.highPk(), 1e-9);
        assertEquals(Direction.UP, queue.direction(), "«Creixent»");
        assertEquals(41.34527537, queue.point().lat(), 1e-9);
        assertEquals("Barcelona", queue.province());
        assertEquals("Circulació amb retencions (NUS TRINITAT)", queue.comment());
        assertEquals(RegionalIncidents.SCT_SOURCE, queue.source());

        var accident = on(batch.rows(), "N-260");
        assertEquals(IncidentType.ACCIDENT, accident.type(), "Retención causada por un accidente");
        assertEquals(Direction.BOTH, accident.direction());
        assertEquals(IncidentType.RESTRICTION, on(batch.rows(), "C-17").type(), "Conos");
        assertEquals(IncidentType.ROADWORKS, on(batch.rows(), "B-420").type());
        assertEquals(IncidentType.CLOSURE, on(batch.rows(), "BV-4023").type(), "Calzada cortada, nivel 4");
        assertEquals(2, batch.rows().stream().filter(i -> i.type() == IncidentType.CLOSURE).count(), "Y nivel 5");
    }

    /** El identificador es el de la copia de la DGT y no cambia con cada versión: no se repiten los avisos. */
    @Test
    void keepsCatalanIdsAcrossVersionsAndSources() throws Exception {
        var rows = LiveIncidents.catalan(resource("sct_live.xml"), NOW).rows();
        assertEquals("GUID-1386767/GUID-1386767-1", on(rows, "B-420").id());
        assertEquals("GUID-1535749/GUID-1535749-1", on(rows, "C-33").id(), "Cuarta versión");
        assertNull(on(rows, "C-33").start(), "La fecha es la del último cambio, no la del inicio");
        assertEquals(Instant.parse("2026-12-27T16:58:39Z"), on(rows, "B-10").start(), "Primera versión");
    }

    /**
     * País Vasco: las dos calzadas del mismo suceso cuentan una vez, el tráfico detenido es un corte y las
     * horas son las de España.
     */
    @Test
    void readsBasqueIncidents() throws Exception {
        var batch = LiveIncidents.basque(resource("euskadi_live.html"), NOW);
        assertNull(batch.published(), "La página no indica su fecha");
        var rows = batch.rows();
        assertEquals(rows.size(), rows.stream().map(Incident::id).distinct().count());

        var accident = on(rows, "A-4102");
        assertEquals(IncidentType.ACCIDENT, accident.type());
        assertEquals(8, accident.fromPk(), 1e-9);
        assertEquals(Instant.parse("2026-12-27T16:42:16Z"), accident.start());
        assertEquals("Vitoria-Gasteiz", accident.municipality());
        assertEquals("Araba/Álava", accident.province());
        assertEquals("Vuelco. Sentido Zumelzu", accident.comment());
        assertEquals(Direction.UNKNOWN, accident.direction(), "Un destino no dice si el PK crece");
        assertEquals(RegionalIncidents.EUSKADI_SOURCE, accident.source());

        assertEquals(2, rows.stream().filter(i -> i.road().equals("AP-8")).count(), "Dos averías, cuatro registros");
        assertTrue(rows.stream().filter(i -> i.road().equals("AP-8")).allMatch(i -> i.type() == IncidentType.VEHICLE));
        assertTrue(rows.stream().filter(i -> i.road().equals("BI-626")).allMatch(i -> i.type() == IncidentType.CLOSURE));
        assertEquals(List.of("oilOnRoad"), on(rows, "A-15").details());
        assertTrue(on(rows, "A-8").details().containsAll(List.of("rockfalls", "abnormalTraffic")));
        assertEquals(IncidentType.OTHER, on(rows, "N-634").type());
    }

    /** Sin incidencias, la lista está vacía; una página distinta o sin novedades en un día es un error. */
    @Test
    void rejectsAnUnknownOrFrozenBasquePage() throws Exception {
        assertTrue(LiveIncidents.basque(stream("var listaRecursos = JSON.parse('[]');"), NOW).rows().isEmpty());
        assertThrows(IOException.class, () -> LiveIncidents.basque(stream("<html>Mantenimiento</html>"), NOW));
        var row = LiveIncidents.basque(page("A-8", "26/12/2026 19:00:00"), NOW).rows().getFirst();
        assertEquals("Alcance. Sentido L'Hospital", row.comment(), "Apóstrofo escapado en el código de la página");
        var frozen = assertThrows(IOException.class,
                () -> LiveIncidents.basque(page("A-8", "26/12/2026 18:00:00"), NOW));
        assertTrue(frozen.getMessage().contains("2026-12-26T17:00:00Z"), frozen.getMessage());
    }

    /** Una nueva avería en el mismo sitio es otra incidencia. */
    @Test
    void tellsApartBasqueIncidentsInTheSamePlace() throws Exception {
        var first = LiveIncidents.basque(page("A-8", "27/12/2026 10:00:00"), NOW).rows().getFirst();
        var second = LiveIncidents.basque(page("A-8", "27/12/2026 17:00:00"), NOW).rows().getFirst();
        assertNotEquals(first.id(), second.id());
    }

    /** Hay registros sin causa o sin destino: el comentario lleva solo lo que se conoce. */
    @Test
    void omitsMissingPartsOfTheBasqueComment() throws Exception {
        assertEquals("Sentido Irun", comment("", "Irun"));
        assertEquals("Vuelco", comment("Vuelco", ""));
    }

    /** Comentario de una incidencia vasca con esa causa y ese destino. */
    private static String comment(String cause, String towards) throws IOException {
        return LiveIncidents.basque(stream("listaRecursos = JSON.parse('[{\"cod_Car\":\"A-8\",\"latitud\":\"43.26\","
                + "\"longitud\":\"-2.93\",\"causa_Inci_Es\":\"" + cause + "\",\"sentido\":\"" + towards + "\"}]');"), NOW)
                .rows().getFirst().comment();
    }

    /** Incidencia catalana con ese tipo, causa y sentido. */
    private static Incident catalan(String kind, String name, String cause, String sense) throws Exception {
        return LiveIncidents.catalan(stream("<FeatureCollection><featureMember><coordinates>2.1,41.3</coordinates>"
                + "<identificador>100001</identificador><carretera>C-16</carretera><tipus>" + kind + "</tipus>"
                + "<descripcio_tipus>" + name + "</descripcio_tipus><causa>" + cause + "</causa><sentit>" + sense
                + "</sentit></featureMember></FeatureCollection>"), null).rows().getFirst();
    }

    /** Tipos que no aparecen en el extracto, y causas que no se reconocen. */
    @Test
    void classifiesOtherCatalanIncidents() throws Exception {
        var snow = catalan("5", "Meteorologia", "Neu", "Decreixent");
        assertEquals(List.of("snowOnRoad"), snow.details());
        assertEquals(Direction.DOWN, snow.direction());
        assertEquals(List.of("badWeather"), catalan("5", "Meteorologia", "x", "").details());
        assertEquals(List.of("roadOrCarriagewayOrLaneManagement"), catalan("4", "Cons", "x", "").details());
        var unknown = catalan("9", "Altres", "x", "");
        assertEquals(IncidentType.OTHER, unknown.type());
        assertEquals(Direction.UNKNOWN, unknown.direction());
        assertNull(unknown.start(), "Sin fecha");
    }
}
