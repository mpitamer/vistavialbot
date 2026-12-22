/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.dgt;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import es.vistavial.adapters.dgt.DatexReader.Batch;
import es.vistavial.domain.Camera;
import es.vistavial.domain.Direction;
import es.vistavial.domain.GeoPoint;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.xml.stream.XMLStreamException;

/**
 * Cámaras de organismos autonómicos y locales que la DGT no publica (opcionales).
 *
 * <ul>
 *   <li>Servei Català de Trànsit: catálogo WFS/GML de cámaras de Cataluña.</li>
 * <li>Open Data Euskadi: cámaras del Gobierno Vasco, de la Diputación Foral de Bizkaia y del Ayuntamiento de
 * Donostia-San Sebastián, en páginas JSON.</li>
 *   <li>Ayuntamiento de Vitoria-Gasteiz: GeoJSON de cámaras urbanas.</li>
 * </ul>
 */
public final class RegionalParsers {

    /** Catálogo de cámaras del Servei Català de Trànsit. */
    public static final String SCT_URL = "https://www.gencat.cat/transit/opendata/cameres.xml";
    /**
     * Organismo de cada valor de {@code font} del catálogo del Servei Català de Trànsit, que también incluye
     * cámaras de algunos ayuntamientos y de Andorra.
     */
    private static final Map<String, String> SCT_ORGANISMS = Map.of(
            "SCT", "Servei Català de Trànsit",
            "Terrassa", "Ajuntament de Terrassa",
            "Andorra", "Govern d'Andorra");
    /** PK en una descripción compuesta: «PK 2+871» es el kilómetro 2,871. */
    private static final Pattern SCT_COMPOUND_PK = Pattern.compile("PK\\s*(\\d+)\\+(\\d{3})");
    /** Lugar entre paréntesis en una descripción compuesta. */
    private static final Pattern SCT_COMPOUND_PLACE = Pattern.compile("\\(([^)]+)\\)");
    /** Imágenes del Servei Català de Trànsit publicadas con {@code http://}, que ese servidor ya no atiende. */
    private static final Pattern SCT_HTTP_IMAGES = Pattern.compile("^http://mct\\.gencat\\.cat/");
    /** Las mismas imágenes con {@code https://}, por si el catálogo llega a publicarlas así. */
    private static final Pattern SCT_HTTPS_IMAGES = Pattern.compile("^https://mct\\.gencat\\.cat/");
    /** Cámaras urbanas del Ayuntamiento de Vitoria-Gasteiz. */
    public static final String VITORIA_URL = "https://www.vitoria-gasteiz.org/c11-01w/cameras?action=list&format=GEOJSON";

    /** Catálogo de cámaras de Open Data Euskadi (paginado: {@code ?_page=N}, desde 1). */
    public static final String EUSKADI_URL = "https://api.euskadi.eus/traffic/v1.0/cameras";
    /** Límite de páginas del catálogo de Euskadi, por si la fuente anunciara un número absurdo. */
    static final int EUSKADI_MAX_PAGES = 100;

    /**
     * Servidores de Euskadi cuyas imágenes no se pueden mostrar: los del Ayuntamiento de Bilbao responden
     * «404» y los del de Vitoria-Gasteiz redirigen a una imagen fija de «sin señal».
     * Sus cámaras se omiten para no ofrecer cámaras que nunca muestran nada.
     */
    static final Set<String> EUSKADI_UNAVAILABLE_HOSTS = Set.of("www.bilbao.eus", "www.vitoria-gasteiz.org");

    /**
     * Antiguo dominio de las imágenes del Gobierno Vasco.
     * El catálogo aún lo publica, pero ese servidor responde «404»: las mismas imágenes están ahora en
     * {@link #TRAFIKOA_HOST}, con la misma ruta.
     */
    private static final Pattern TRAFIKOA_OLD = Pattern.compile("^https?://www\\.trafikoa\\.(?:eus|net)/");
    /** Servidor actual de las imágenes del Gobierno Vasco. */
    static final String TRAFIKOA_HOST = "https://apps.trafikoa.euskadi.eus/";
    /** Código interno que el catálogo vasco antepone al nombre: «CCTV 12 - Zarautz». */
    private static final Pattern CCTV_PREFIX = Pattern.compile("^CCTV\\s*\\d+\\s*-\\s*");
    /** Guion con espacios alrededor en un nombre de carretera: «N - 637». */
    private static final Pattern ROAD_HYPHEN = Pattern.compile("\\s*-\\s*");
    /** Espacios en blanco seguidos. */
    private static final Pattern SPACES = Pattern.compile("\\s+");
    /** Carretera sin guion entre letras y número: «A8». */
    private static final Pattern ROAD_WITHOUT_HYPHEN = Pattern.compile("^([A-Z]{1,3})(\\d+)$");
    /** Radial con número arábigo, que la DGT escribe en romanos: «N-1» es la N-I. */
    private static final Pattern RADIAL = Pattern.compile("^N-([1-6])$");

    /** Organismo de cada {@code sourceId} de Open Data Euskadi (véase {@code /traffic/v1.0/sources}). */
    private static final Map<String, String> EUSKADI_SOURCES = Map.of(
            "1", "Gobierno Vasco",
            "2", "Diputación Foral de Bizkaia",
            "3", "Diputación Foral de Álava",
            "4", "Diputación Foral de Gipuzkoa",
            "5", "Ayuntamiento de Bilbao",
            "6", "Ayuntamiento de Vitoria-Gasteiz",
            "7", "Ayuntamiento de Donostia-San Sebastián");

    /** Lector JSON compartido (es seguro entre hilos). */
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Clase de utilidades: no se instancia. */
    private RegionalParsers() {
    }

    /**
     * Identificador estable a partir de la URL de la imagen: estas fuentes no publican identificadores, y los
     * favoritos guardados deben seguir funcionando tras cada recarga.
     *
     * @param prefix prefijo de la fuente (p. ej. {@code sct-})
     * @param url URL de la imagen
     * @return el identificador
     */
    private static String stableId(String prefix, String url) {
        return prefix + UUID.nameUUIDFromBytes(url.getBytes(StandardCharsets.UTF_8)).toString().substring(0, 13);
    }

    /**
     * Catálogo GML del Servei Català de Trànsit. Las coordenadas vienen como «lon,lat».
     *
     * @param in contenido GML
     * @return las cámaras (sin fecha de publicación)
     * @throws XMLStreamException si el documento no es válido
     */
    public static Batch<Camera> sct(InputStream in) throws XMLStreamException {
        return DatexReader.read(in, "featureMember", "FeatureCollection", r -> {
            String[] lonLat = r.first("coordinates", "pos").strip().split("[,\\s]+");
            String url = r.first("link");
            if (lonLat.length < 2 || !url.startsWith("http")) {
                return null;
            }
            var point = new GeoPoint(DatexReader.parseNumber(lonLat[1]), DatexReader.parseNumber(lonLat[0]));
            String font = r.first("font");
            SctPlace place = sctPlace(r.first("carretera"), r.first("municipi"), font, r.number("pk"));
            if (place.road().isBlank()) {
                return null;
            }
            return new Camera(sctId(url), ExternalText.label(place.road()), place.pk(),
                    Direction.UNKNOWN, point, place.destination(), "",
                    sctImage(url), SCT_ORGANISMS.getOrDefault(font, font.isBlank() ? SCT_ORGANISMS.get("SCT") : font));
        });
    }

    /**
     * Carretera, PK y lugar de una cámara del Servei Català de Trànsit.
     *
     * @param road carretera, o municipio si la cámara se agrupa por municipio
     * @param pk punto kilométrico ({@code NaN} si no se conoce)
     * @param destination lugar que nombra la cámara
     */
    private record SctPlace(String road, double pk, String destination) {
    }

    /**
     * Carretera, PK y lugar de una cámara del Servei Català de Trànsit a partir de sus campos.
     *
     * @param carretera campo {@code carretera}: carretera, descripción compuesta o calle
     * @param municipi campo {@code municipi}
     * @param font organismo que publica la cámara
     * @param pk campo {@code pk}
     * @return la ubicación; su carretera queda en blanco si no hay ni carretera ni municipio
     */
    private static SctPlace sctPlace(String carretera, String municipi, String font, double pk) {
        SctPlace place;
        if (carretera.contains("/")) {
            place = sctCompoundPlace(carretera, municipi, pk);
        } else if (!Double.isFinite(pk) && !font.equals("SCT") && !municipi.isBlank()) {
            // Cámara urbana de un ayuntamiento: se agrupa por municipio y se nombra por su calle o plaza.
            place = new SctPlace(municipi, pk, carretera);
        } else {
            place = new SctPlace(carretera, pk, municipi);
        }
        if (place.road().isBlank()) {
            // Sin carretera: se agrupa por municipio para que no aparezca sin nombre.
            return new SctPlace(municipi, place.pk(), place.destination());
        }
        return place;
    }

    /**
     * Ubicación a partir de una descripción compuesta, como «CG2 / PK 2+871 (La Bartra) / 1.175 metres»:
     * carretera, PK y lugar.
     * Si falta el PK o el lugar se conservan los de los campos propios.
     *
     * @param carretera descripción compuesta
     * @param municipi campo {@code municipi}, lugar si la descripción no lo da
     * @param pk campo {@code pk}, PK si la descripción no lo da
     * @return la ubicación
     */
    private static SctPlace sctCompoundPlace(String carretera, String municipi, double pk) {
        String road = regionalRoad(carretera.substring(0, carretera.indexOf('/')));
        double exact = pk;
        var exactPk = SCT_COMPOUND_PK.matcher(carretera);
        if (exactPk.find()) {
            exact = Integer.parseInt(exactPk.group(1)) + Integer.parseInt(exactPk.group(2)) / 1000.0;
        }
        String destination = municipi;
        var place = SCT_COMPOUND_PLACE.matcher(carretera);
        if (place.find()) {
            destination = place.group(1).strip();
        }
        return new SctPlace(road, exact, destination);
    }

    /**
     * Dirección utilizable de una imagen del catálogo del Servei Català de Trànsit.
     * El catálogo publica las del servidor {@code mct.gencat.cat} con {@code http://}, pero ese servidor ya
     * solo responde por HTTPS (por HTTP la conexión no llega a establecerse).
     * Algunos enlaces llevan además espacios o saltos de línea al final.
     *
     * @param url enlace publicado
     * @return la dirección que se puede descargar
     */
    static String sctImage(String url) {
        String clean = url.strip();
        return SCT_HTTP_IMAGES.matcher(clean).replaceFirst("https://mct.gencat.cat/");
    }

    /**
     * Identificador de una cámara del Servei Català de Trànsit.
     * Sale siempre de la forma {@code http://} del enlace (la que publica hoy el catálogo), aunque el
     * catálogo pase a publicarlo con {@code https://}: así los favoritos guardados siguen encontrando su
     * cámara.
     *
     * @param url enlace publicado
     * @return el identificador
     */
    static String sctId(String url) {
        return stableId("sct-", SCT_HTTPS_IMAGES.matcher(url.strip()).replaceFirst("http://mct.gencat.cat/"));
    }

    /**
     * Cámaras urbanas de Vitoria-Gasteiz (GeoJSON).
     *
     * @param in contenido GeoJSON
     * @return las cámaras (sin fecha de publicación)
     * @throws IOException si el contenido no es JSON válido
     */
    public static Batch<Camera> vitoria(InputStream in) throws IOException {
        var cameras = new ArrayList<Camera>();
        for (JsonNode feature : JSON.readTree(in).path("features")) {
            JsonNode properties = feature.path("properties");
            JsonNode coordinates = feature.at("/geometry/coordinates");
            String url = properties.path("imagen").asText("");
            if (coordinates.size() < 2 || !url.startsWith("http")) {
                continue;
            }
            String name = ExternalText.clean(properties.path("nombre").asText("").split("#")[0].strip());
            cameras.add(new Camera(stableId("vg-", url), "Vitoria-Gasteiz", Double.NaN, Direction.UNKNOWN,
                    new GeoPoint(coordinates.get(1).asDouble(), coordinates.get(0).asDouble()), name, "Álava", url,
                    "Ayuntamiento de Vitoria-Gasteiz"));
        }
        if (cameras.isEmpty()) {
            throw new IOException("GeoJSON sin cámaras");
        }
        return new Batch<>(cameras, null);
    }

    // ---------------------------------------------------------------- Open Data Euskadi

    /** Abre una página del catálogo de Euskadi (numeradas desde 1). */
    @FunctionalInterface
    public interface PageSource {
        /**
         * Contenido de la página {@code page}.
         *
         * @param page número de página, desde 1
         * @return el contenido JSON de la página
         * @throws Exception si no se puede descargar
         */
        InputStream open(int page) throws Exception;
    }

    /**
     * Una página del catálogo de Euskadi.
     *
     * @param cameras     cámaras con imagen utilizable
     * @param received    elementos recibidos en la página, utilizables o no
     * @param currentPage número de página que dice ser, o 0 si no lo indica
     * @param totalPages  número de páginas que anuncia la fuente, o 0 si no lo indica
     * @param totalItems  número total de elementos que anuncia la fuente, o -1 si no lo indica
     */
    record EuskadiPage(List<Camera> cameras, int received, int currentPage, int totalPages, int totalItems) {
    }

    /**
     * Catálogo completo de cámaras de Open Data Euskadi: lee todas sus páginas.
     * Las cámaras repetidas (algunas figuran con dos organismos) se cuentan una sola vez, por su imagen.
     *
     * <p>Un catálogo incompleto se rechaza entero, para conservar el anterior en lugar de publicar uno a
     * medias: si anuncia más de {@link #EUSKADI_MAX_PAGES} páginas, si una página dice ser otra (una página
     * repetida quedaría oculta al descartar las cámaras repetidas), si una página contradice el número de
     * páginas o de elementos que anunció la primera (el catálogo cambió mientras se descargaba) o si se
     * reciben menos elementos de los anunciados.
     *
     * @param pages acceso a las páginas
     * @return las cámaras (sin fecha de publicación)
     * @throws IOException si una página no es JSON válido, el catálogo está incompleto o no tiene ninguna
     * cámara utilizable
     * @throws Exception si {@code pages} no puede abrir una página
     */
    public static Batch<Camera> euskadi(PageSource pages) throws Exception {
        EuskadiPage first = euskadiPage(pages, 1);
        // La primera página fija el tamaño del catálogo; las demás no pueden cambiarlo.
        int total = Math.max(1, first.totalPages());
        if (total > EUSKADI_MAX_PAGES) {
            throw new IOException("Catálogo de Euskadi: anuncia " + total + " páginas, más que el límite de "
                    + EUSKADI_MAX_PAGES);
        }
        int announced = first.totalItems();
        int received = first.received();
        var byImage = new LinkedHashMap<String, Camera>();
        first.cameras().forEach(c -> byImage.putIfAbsent(c.imageUrl(), c));
        for (int page = 2; page <= total; page++) {
            EuskadiPage read = euskadiPage(pages, page);
            requireSameCatalogue(read, page, total, announced);
            if (announced < 0) {
                announced = read.totalItems();
            }
            received += read.received();
            read.cameras().forEach(c -> byImage.putIfAbsent(c.imageUrl(), c));
        }
        if (announced >= 0 && received < announced) {
            throw new IOException("Catálogo de Euskadi incompleto: anuncia " + announced + " elementos y llegaron "
                    + received);
        }
        if (byImage.isEmpty()) {
            throw new IOException("Catálogo de Euskadi sin cámaras con imagen");
        }
        return new Batch<>(List.copyOf(byImage.values()), null);
    }

    /**
     * Comprueba que una página posterior a la primera anuncia el mismo catálogo: el mismo número de páginas y
     * de elementos.
     * Un dato que la página no indica no se compara.
     *
     * @param read      página leída
     * @param page      número de página
     * @param total     páginas que anunció la primera
     * @param announced elementos anunciados hasta ahora, o negativo si ninguna página los indicó
     * @throws IOException si el catálogo cambió durante la descarga
     */
    private static void requireSameCatalogue(EuskadiPage read, int page, int total, int announced)
            throws IOException {
        if (read.totalPages() != 0 && read.totalPages() != total
                || announced >= 0 && read.totalItems() >= 0 && read.totalItems() != announced) {
            throw new IOException("Catálogo de Euskadi: la página " + page + " anuncia " + read.totalPages()
                    + " páginas y " + read.totalItems() + " elementos, y la primera " + total + " y " + announced
                    + " (ha cambiado durante la descarga)");
        }
    }

    /**
     * Descarga e interpreta una página del catálogo de Euskadi, comprobando que es la pedida.
     *
     * @param pages acceso a las páginas
     * @param page  número de página, desde 1
     * @return la página
     * @throws IOException si no es JSON válido o llega otra página
     * @throws Exception si {@code pages} no puede abrirla
     */
    private static EuskadiPage euskadiPage(PageSource pages, int page) throws Exception {
        EuskadiPage read;
        try (InputStream in = pages.open(page)) {
            read = euskadiPage(in);
        }
        if (read.currentPage() != 0 && read.currentPage() != page) {
            throw new IOException("Catálogo de Euskadi: se pidió la página " + page + " y llegó la "
                    + read.currentPage());
        }
        return read;
    }

    /**
     * Interpreta una página del catálogo de Euskadi.
     *
     * @param in contenido JSON de la página
     * @return la página
     * @throws IOException si no es JSON o no es una página del catálogo
     */
    static EuskadiPage euskadiPage(InputStream in) throws IOException {
        JsonNode root = JSON.readTree(in);
        if (!root.has("cameras")) {
            throw new IOException("La respuesta no es una página del catálogo de cámaras de Euskadi");
        }
        var cameras = new ArrayList<Camera>();
        for (JsonNode node : root.path("cameras")) {
            Camera camera = euskadiCamera(node);
            if (camera != null) {
                cameras.add(camera);
            }
        }
        return new EuskadiPage(cameras, root.path("cameras").size(), root.path("currentPage").asInt(0),
                Math.max(0, root.path("totalPages").asInt(0)), root.path("totalItems").asInt(-1));
    }

    /**
     * Una cámara del catálogo de Euskadi, o {@code null} si no tiene imagen que se pueda mostrar o carece de
     * posición.
     * La fuente no publica hacia qué sentido enfoca cada cámara.
     *
     * @param node elemento del catálogo
     * @return la cámara, o {@code null}
     */
    static Camera euskadiCamera(JsonNode node) {
        String url = euskadiImage(node.path("urlImage").asText(""));
        if (url == null) {
            return null;
        }
        GeoPoint point = euskadiPoint(DatexReader.parseNumber(node.path("latitude").asText("")),
                DatexReader.parseNumber(node.path("longitude").asText("")));
        if (point == null || !nearEuskadi(point)) {
            return null; // Sin posición o con una absurda (el catálogo sitúa alguna cámara en Francia).
        }
        String name = CCTV_PREFIX
                    .matcher(ExternalText.clean(node.path("cameraName").asText(""))).replaceFirst("").strip();
        String road = regionalRoad(ExternalText.clean(node.path("road").asText("")));
        double pk = euskadiPk(node.path("kilometer").asText(""));
        if (road.isBlank()) {
            // Cámara urbana sin carretera: se agrupa por su nombre, como las de Cataluña sin carretera.
            road = ExternalText.label(name);
            pk = Double.NaN;
        }
        if (road.isBlank()) {
            return null;
        }
        String source = EUSKADI_SOURCES.getOrDefault(node.path("sourceId").asText(""), "Open Data Euskadi");
        return new Camera(stableId("eus-", url), road, pk, Direction.UNKNOWN, point, name, "", url, source);
    }

    /**
     * Comprobación de verosimilitud: el punto está en el País Vasco o sus alrededores.
     *
     * @param p punto
     * @return {@code true} si es plausible
     */
    private static boolean nearEuskadi(GeoPoint p) {
        return p.lat() >= 42.3 && p.lat() <= 43.6 && p.lon() >= -3.7 && p.lon() <= -1.5;
    }

    /**
     * URL de imagen utilizable: absoluta, de un servidor que la sirve y, si es del Gobierno Vasco, en su
     * dominio actual.
     * Devuelve {@code null} si la cámara no tiene imagen que mostrar.
     *
     * @param raw URL publicada
     * @return la URL utilizable, o {@code null}
     */
    static String euskadiImage(String raw) {
        String url = raw.strip();
        if (!url.startsWith("http")) {
            return null; // Sin imagen o ruta relativa de una web municipal.
        }
        url = TRAFIKOA_OLD.matcher(url).replaceFirst(TRAFIKOA_HOST);
        try {
            String host = URI.create(url).getHost();
            return host == null || EUSKADI_UNAVAILABLE_HOSTS.contains(host.toLowerCase(Locale.ROOT)) ? null : url;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Posición de una cámara de Euskadi.
     * La fuente mezcla grados (latitud y longitud) y coordenadas UTM del huso 30 (ETRS89) en los mismos
     * campos: en ese caso «latitude» es la coordenada norte y «longitude» la este.
     *
     * @param latitude campo «latitude» (grados o coordenada norte UTM)
     * @param longitude campo «longitude» (grados o coordenada este UTM)
     * @return el punto, o {@code null} si los valores no son plausibles
     */
    static GeoPoint euskadiPoint(double latitude, double longitude) {
        if (!Double.isFinite(latitude) || !Double.isFinite(longitude) || latitude == 0 && longitude == 0) {
            return null;
        }
        try {
            if (Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180) {
                return new GeoPoint(latitude, longitude);
            }
            return utm(30, longitude, latitude);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Convierte coordenadas UTM del hemisferio norte (elipsoide GRS80, el de ETRS89, prácticamente igual a
     * WGS84) a latitud y longitud, con las series de Snyder (precisión inferior al milímetro en un huso).
     *
     * @param zone     huso UTM
     * @param easting  coordenada este, en metros
     * @param northing coordenada norte, en metros
     * @return el punto en latitud y longitud
     * @throws IllegalArgumentException si el resultado queda fuera de rango
     */
    static GeoPoint utm(int zone, double easting, double northing) {
        double k0 = 0.9996;
        double a = 6_378_137;
        double f = 1 / 298.257222101;
        double e2 = f * (2 - f);
        double ep2 = e2 / (1 - e2);
        double x = easting - 500_000;
        double mu = northing / k0 / (a * (1 - e2 / 4 - 3 * e2 * e2 / 64 - 5 * e2 * e2 * e2 / 256));
        double e1 = (1 - Math.sqrt(1 - e2)) / (1 + Math.sqrt(1 - e2));
        double phi = mu + (3 * e1 / 2 - 27 * Math.pow(e1, 3) / 32) * Math.sin(2 * mu)
                + (21 * e1 * e1 / 16 - 55 * Math.pow(e1, 4) / 32) * Math.sin(4 * mu)
                + 151 * Math.pow(e1, 3) / 96 * Math.sin(6 * mu) + 1097 * Math.pow(e1, 4) / 512 * Math.sin(8 * mu);
        double sin = Math.sin(phi);
        double cos = Math.cos(phi);
        double tan = Math.tan(phi);
        double n1 = a / Math.sqrt(1 - e2 * sin * sin);
        double t1 = tan * tan;
        double c1 = ep2 * cos * cos;
        double r1 = a * (1 - e2) / Math.pow(1 - e2 * sin * sin, 1.5);
        double d = x / (n1 * k0);
        double lat = phi - n1 * tan / r1 * (d * d / 2
                - (5 + 3 * t1 + 10 * c1 - 4 * c1 * c1 - 9 * ep2) * Math.pow(d, 4) / 24
                + (61 + 90 * t1 + 298 * c1 + 45 * t1 * t1 - 252 * ep2 - 3 * c1 * c1) * Math.pow(d, 6) / 720);
        double lon = (d - (1 + 2 * t1 + c1) * Math.pow(d, 3) / 6
                + (5 - 2 * c1 + 28 * t1 - 3 * c1 * c1 + 8 * ep2 + 24 * t1 * t1) * Math.pow(d, 5) / 120) / cos;
        return new GeoPoint(Math.toDegrees(lat), (zone - 1) * 6 - 177 + Math.toDegrees(lon));
    }

    /**
     * PK de Euskadi: «016+500» (km y metros) o «91.000». Devuelve {@code NaN} si no se publica.
     *
     * @param raw PK publicado
     * @return el PK en kilómetros, o {@code NaN}
     */
    static double euskadiPk(String raw) {
        String text = raw.strip();
        int plus = text.indexOf('+');
        if (plus > 0) {
            double km = DatexReader.parseNumber(text.substring(0, plus));
            double metres = DatexReader.parseNumber(text.substring(plus + 1));
            return Double.isFinite(km) && Double.isFinite(metres) ? km + metres / 1000 : Double.NaN;
        }
        return DatexReader.parseNumber(text);
    }

    /**
     * Nombre de carretera de una fuente autonómica con el formato de la DGT: «N - 637» → «N-637», «A8» →
     * «A-8» y las radiales en romanos, «N-1» → «N-I», para que coincidan con las cámaras y las incidencias de
     * la DGT.
     *
     * @param raw nombre publicado
     * @return el nombre con el formato de la DGT
     */
    static String regionalRoad(String raw) {
        String road = ROAD_HYPHEN.matcher(raw.strip()).replaceAll("-");
        road = SPACES.matcher(road).replaceAll(" ").toUpperCase(Locale.ROOT);
        var matcher = ROAD_WITHOUT_HYPHEN.matcher(road);
        if (matcher.matches()) {
            road = matcher.group(1) + "-" + matcher.group(2);
        }
        var radial = RADIAL.matcher(road);
        if (radial.matches()) {
            road = "N-" + new String[] {"I", "II", "III", "IV", "V", "VI"}[Integer.parseInt(radial.group(1)) - 1];
        }
        return ExternalText.label(road);
    }
}
