/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.dgt;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import es.vistavial.adapters.dgt.DatexReader.Batch;
import es.vistavial.adapters.dgt.DatexReader.Row;
import es.vistavial.application.Municipalities;
import es.vistavial.domain.Direction;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.domain.Municipality;
import es.vistavial.domain.Region;
import es.vistavial.domain.Roads;
import es.vistavial.domain.Severity;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import javax.xml.stream.XMLStreamException;

/**
 * Incidencias de Cataluña y del País Vasco leídas directamente de sus organismos, sin pasar por la copia de
 * la DGT ({@link RegionalIncidents}), que a veces deja de actualizarse durante días.
 *
 * <ul>
 * <li><b>Servei Català de Trànsit</b>: fichero GML de datos abiertos, solo con las incidencias vigentes.</li>
 * <li><b>Gobierno Vasco</b>: los datos que su página de incidencias incluye para dibujar el mapa.
 * La API de Open Data Euskadi no sirve: devuelve todas las del día sin decir cuáles han terminado.</li>
 * </ul>
 *
 * <p>Ninguna de las dos publica la provincia: se toma la del municipio más próximo.
 */
public final class LiveIncidents {

    /** Incidencias vigentes del Servei Català de Trànsit. */
    public static final String CATALONIA_URL = "https://www.gencat.cat/transit/opendata/incidenciesGML.xml";
    /** Página de incidencias vigentes del Gobierno Vasco. */
    public static final String BASQUE_URL =
            "https://apps.trafikoa.euskadi.eus/wps/portal/trafico/incidenciasTrafico";
    /**
     * Tiempo sin novedades con el que la página vasca se da por congelada: no indica su fecha, pero las obras
     * se renuevan cada madrugada.
     */
    static final Duration BASQUE_MAX_SILENCE = Duration.ofHours(24);

    /** Lector JSON compartido (es seguro entre hilos). */
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Lo que precede a los datos en la página vasca. */
    private static final String BASQUE_DATA = "listaRecursos = JSON.parse('";
    /** Fechas de la página vasca, en hora de España. */
    private static final DateTimeFormatter BASQUE_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");
    /** Hora de España. */
    private static final ZoneId SPAIN = ZoneId.of("Europe/Madrid");

    /**
     * Expresión, sin tildes ni mayúsculas, que indica un código DATEX II en el texto de la causa.
     *
     * @param text expresión que se busca
     * @param code código
     */
    private record Term(Pattern text, String code) {
        /**
         * Crea el término a partir del texto de la expresión.
         *
         * @param regex expresión regular
         * @param code código
         */
        Term(String regex, String code) {
            this(Pattern.compile(regex), code);
        }
    }

    /** Causas en catalán y en castellano; el orden no importa: {@link DatexVocabulary} elige la más grave. */
    private static final List<Term> CAUSES = List.of(
            new Term("\\baccident", "accident"),
            new Term("\\baveria|\\bavaria", "brokenDownVehicle"),
            new Term("\\baceite|\\bgasoil|\\boli\\b", "oilOnRoad"),
            new Term("desprendimiento|despreniment|esllavissad", "rockfalls"),
            new Term("caida de objetos|obstac|\\bobjecte", "objectOnTheRoad"),
            new Term("\\banimal", "animalOnRoad"),
            new Term("\\bnieve|\\bneu\\b|nevada", "snowOnRoad"),
            new Term("\\bhielo|\\bgel\\b|\\bglac", "ice"),
            new Term("\\bniebla|\\bboira", "fog"),
            new Term("\\bviento|\\bvent\\b", "strongWinds"),
            new Term("\\blluvia|\\bpluja", "heavyRain"),
            new Term("inundaci", "flooding"),
            new Term("retencion|congestion", "abnormalTraffic"),
            new Term("^obras?$", "roadworks"),
            new Term("^mantenimiento$", "maintenanceWork"),
            new Term("^cancel", "laneClosures"),
            new Term("^inversio", "contraflow"));
    /** Clases de obra del Servei Català de Trànsit, con el código que les da la copia de la DGT. */
    private static final List<Term> WORKS = List.of(
            new Term("\\bferm\\b", "resurfacingWork"),
            new Term("neteja", "clearingAction"),
            new Term("jardineria|esbross|\\bpoda", "treeAndVegetationCuttingWork"));

    /** Clase de utilidades: no se instancia. */
    private LiveIncidents() {
    }

    /**
     * Incidencias vigentes de Cataluña.
     *
     * @param in contenido GML
     * @param published fecha del fichero, o {@code null} si no se conoce
     * @return las incidencias, con esa fecha
     * @throws XMLStreamException si el documento no es válido o ninguna incidencia se puede interpretar
     */
    public static Batch<Incident> catalan(InputStream in, Instant published) throws XMLStreamException {
        return new Batch<>(DatexReader.read(in, "featureMember", "FeatureCollection", LiveIncidents::catalan).rows(),
                published);
    }

    /**
     * Una incidencia de Cataluña, o {@code null} si le falta la carretera o el identificador.
     * El identificador publicado termina en dos cifras de versión: sin ellas es el de la copia de la DGT, de
     * modo que cambiar de versión o de fuente no repite los avisos.
     * La fecha es la del último cambio: solo vale como inicio en la primera versión.
     *
     * @param r entrada del fichero
     * @return la incidencia, o {@code null}
     */
    private static Incident catalan(Row r) {
        String id = r.first("identificador");
        String road = RegionalParsers.regionalRoad(r.first("carretera"));
        String[] lonLat = r.first("coordinates").split("[,\\s]+");
        if (id.length() < 3 || road.isBlank() || lonLat.length < 2) {
            return null;
        }
        var point = new GeoPoint(DatexReader.parseNumber(lonLat[1]), DatexReader.parseNumber(lonLat[0]));
        String guid = "GUID-" + id.substring(0, id.length() - 2);
        var details = catalanDetails(r);
        String towards = r.first("cap_a");
        return new Incident(guid + "/" + guid + "-1", road, r.number("pk_inici"), r.number("pk_fi"),
                catalanDirection(r.first("sentit")), point, "", province(point, Region.CATALONIA),
                DatexVocabulary.classify(details), details, Severity.UNKNOWN,
                id.endsWith("01") ? catalanDate(r.first("data")) : null, null,
                (r.first("descripcio") + (towards.isBlank() ? "" : " (" + towards.strip() + ")")).strip(),
                RegionalIncidents.SCT_SOURCE);
    }

    /**
     * Códigos de una incidencia de Cataluña según su tipo (2, retención; 3, obras; 4, conos; el resto,
     * meteorología y otras), su causa y si la calzada está cortada (nivel 5).
     *
     * @param r entrada del fichero
     * @return los códigos, sin repetir
     */
    private static List<String> catalanDetails(Row r) {
        var codes = new ArrayList<String>();
        if (r.first("nivell").equals("5") || Roads.fold(r.first("descripcio")).contains("calcada tallada")) {
            codes.add("roadClosed");
        }
        String kind = r.first("tipus");
        var cause = codes(r.first("causa"), kind.equals("3") ? WORKS : CAUSES);
        codes.addAll(cause);
        if (kind.equals("2")) {
            codes.add("abnormalTraffic");
        } else if (cause.isEmpty()) {
            codes.addAll(genericCodes(kind, r.first("descripcio_tipus")));
        }
        return List.copyOf(codes);
    }

    /**
     * Código de una incidencia de Cataluña cuya causa no se reconoce, según su tipo.
     *
     * @param kind tipo
     * @param name nombre del tipo
     * @return el código, o ninguno si el tipo tampoco se conoce
     */
    private static List<String> genericCodes(String kind, String name) {
        return switch (kind) {
            case "3" -> List.of("roadworks");
            case "4" -> List.of("roadOrCarriagewayOrLaneManagement");
            default -> Roads.fold(name).startsWith("meteo") ? List.of("badWeather") : List.of();
        };
    }

    /**
     * Sentido respecto al PK: «Creixent», «Decreixent» o «Ambdos sentits».
     *
     * @param text sentido publicado
     * @return el sentido
     */
    private static Direction catalanDirection(String text) {
        String sense = Roads.fold(text);
        if (sense.startsWith("creix")) {
            return Direction.UP;
        }
        if (sense.startsWith("decreix")) {
            return Direction.DOWN;
        }
        return sense.startsWith("amb") ? Direction.BOTH : Direction.UNKNOWN;
    }

    /**
     * Fecha con el formato de las cabeceras HTTP («Sun, 27 Dec 2026 16:58:39 GMT»).
     *
     * @param text fecha; puede ser {@code null}
     * @return el instante, o {@code null} si no es válida
     */
    static Instant catalanDate(String text) {
        try {
            return text == null ? null : Instant.from(DateTimeFormatter.RFC_1123_DATE_TIME.parse(text));
        } catch (DateTimeException e) {
            return null;
        }
    }

    /**
     * Incidencias vigentes del País Vasco.
     * La página repite cada una por calzada, con unos metros de diferencia: se conserva la primera.
     *
     * @param in página en castellano
     * @param now instante actual
     * @return las incidencias (sin fecha de publicación)
     * @throws IOException si la página no contiene los datos o no tiene novedades desde hace
     * {@link #BASQUE_MAX_SILENCE}
     */
    public static Batch<Incident> basque(InputStream in, Instant now) throws IOException {
        String page = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        int start = page.indexOf(BASQUE_DATA);
        if (start < 0) {
            throw new IOException("La página del Gobierno Vasco no contiene las incidencias");
        }
        // En el código de la página los apóstrofos van escapados, y en JSON no es válido.
        JsonNode rows = JSON.readTree(page.substring(start + BASQUE_DATA.length()).replace("\\'", "'"));
        if (rows.size() > DatexReader.MAX_ROWS) {
            throw new IOException("Más de " + DatexReader.MAX_ROWS + " registros");
        }
        var incidents = new LinkedHashMap<String, Incident>();
        for (JsonNode row : rows) {
            Incident incident = basque(row);
            if (incident != null) {
                incidents.putIfAbsent(incident.id(), incident);
            }
        }
        if (incidents.isEmpty() && !rows.isEmpty()) {
            throw new IOException("Ninguna incidencia interpretable de " + rows.size());
        }
        Instant newest = incidents.values().stream().map(Incident::start).filter(Objects::nonNull)
                .max(Instant::compareTo).orElse(now);
        if (newest.isBefore(now.minus(BASQUE_MAX_SILENCE))) {
            throw new IOException("Datos sin novedades desde " + newest);
        }
        return new Batch<>(List.copyOf(incidents.values()), null);
    }

    /**
     * Una incidencia del País Vasco, o {@code null} si le falta la carretera o su posición no es válida.
     * Su sentido es un destino («Irun»), que no dice si el PK crece: se muestra en el comentario.
     *
     * @param row registro de la página
     * @return la incidencia, o {@code null}
     */
    private static Incident basque(JsonNode row) {
        String road = RegionalParsers.regionalRoad(text(row, "cod_Car"));
        GeoPoint point;
        try {
            point = new GeoPoint(DatexReader.parseNumber(text(row, "latitud")),
                    DatexReader.parseNumber(text(row, "longitud")));
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (road.isBlank()) {
            return null;
        }
        String cause = text(row, "causa_Inci_Es");
        String towards = Roads.titleCase(text(row, "sentido"));
        String updated = text(row, "fech_Ult_Act");
        double pk = DatexReader.parseNumber(text(row, "pk_Ini"));
        var details = basqueDetails(row, cause);
        String key = String.join("|", Roads.key(road), String.valueOf(pk), towards, cause, updated);
        return new Incident("eus-h" + String.format("%08x", key.hashCode()), road, pk, Double.NaN, Direction.UNKNOWN,
                point, text(row, "municipio"), province(point, Region.BASQUE_COUNTRY),
                DatexVocabulary.classify(details), details, Severity.UNKNOWN, basqueDate(updated), null,
                comment(cause, towards), RegionalIncidents.EUSKADI_SOURCE);
    }

    /**
     * Comentario de una incidencia del País Vasco: «Vuelco. Sentido Irun», o solo la parte que se conozca.
     *
     * @param cause causa; puede estar vacía
     * @param towards destino; puede estar vacío
     * @return el comentario
     */
    private static String comment(String cause, String towards) {
        if (towards.isEmpty()) {
            return cause;
        }
        return (cause.isEmpty() ? "" : cause + ". ") + "Sentido " + towards;
    }

    /**
     * Códigos de una incidencia del País Vasco: el tráfico detenido ({@code STOP}) es un corte, como en la
     * copia de la DGT.
     *
     * @param row registro de la página
     * @param cause causa
     * @return los códigos, sin repetir
     */
    private static List<String> basqueDetails(JsonNode row, String cause) {
        var codes = new ArrayList<String>();
        if (text(row, "afeccion").equals("STOP")) {
            codes.add("roadClosed");
        }
        if (text(row, "tip_Inci_Es").equals("Accidente")) {
            codes.add("accident");
        }
        codes.addAll(codes(cause, CAUSES));
        if (!text(row, "retenciones").isEmpty()) {
            codes.add("abnormalTraffic");
        }
        return codes.stream().distinct().toList();
    }

    /**
     * Fecha de la página vasca.
     *
     * @param text fecha y hora de España
     * @return el instante, o {@code null} si no es válida
     */
    private static Instant basqueDate(String text) {
        try {
            return LocalDateTime.parse(text, BASQUE_DATE).atZone(SPAIN).toInstant();
        } catch (DateTimeException e) {
            return null;
        }
    }

    /**
     * Texto de un campo, limpio ({@link ExternalText#clean}).
     *
     * @param row registro
     * @param field campo
     * @return el texto, o cadena vacía
     */
    private static String text(JsonNode row, String field) {
        return ExternalText.clean(row.path(field).asText("")).strip();
    }

    /**
     * Códigos de los términos que aparecen en un texto.
     *
     * @param text causa publicada
     * @param terms términos que se buscan
     * @return los códigos, sin repetir
     */
    private static List<String> codes(String text, List<Term> terms) {
        String folded = Roads.fold(text);
        return terms.stream().filter(t -> t.text().matcher(folded).find()).map(Term::code).distinct().toList();
    }

    /**
     * Provincia del municipio de la comunidad más próximo al punto, con su nombre oficial.
     *
     * @param point posición
     * @param region comunidad
     * @return la provincia
     */
    private static String province(GeoPoint point, Region region) {
        return Municipalities.spain().nearest(point, region).map(Municipality::province)
                .map(RegionalIncidents::officialProvince).orElse("");
    }
}
