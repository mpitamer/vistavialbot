/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.dgt;

import es.vistavial.adapters.dgt.DatexReader.Batch;
import es.vistavial.application.CameraCatalog;
import es.vistavial.application.GeoGrid;
import es.vistavial.application.IncidentIndex;
import es.vistavial.domain.Camera;
import es.vistavial.domain.Direction;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.domain.Panel;
import es.vistavial.domain.Region;
import es.vistavial.domain.Roads;
import es.vistavial.ports.TrafficSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Descarga periódicamente las publicaciones de la DGT y las autonómicas y las mantiene en memoria.
 *
 * <p>La DGT no gestiona el tráfico de Cataluña ni del País Vasco.
 * Para que allí el bot funcione como en el resto de España se añaden las cámaras y las incidencias de sus
 * organismos: el Servei Català de Trànsit ({@code sct.enabled}) y el Gobierno Vasco, con la Diputación Foral
 * de Bizkaia ({@code euskadi.enabled}).
 * Las cámaras de todas las fuentes forman un solo catálogo y las incidencias, un solo parte.
 *
 * <p>Si una actualización falla, se conserva la última versión válida y se registra el error; el bot sigue
 * funcionando e informa de la antigüedad de los datos.
 * Las incidencias autonómicas que lleven más de {@link #REGIONAL_MAX_AGE} sin poder actualizarse se retiran
 * del parte, para no mostrar como vigentes accidentes que quizá ya se resolvieron.
 *
 * <p>Las consultas nunca esperan a una descarga: leen el último catálogo y el último parte publicados (campos
 * {@code volatile} con objetos inmutables), y cada descarga correcta los sustituye enteros.
 * La lista de fuentes, con su frecuencia y tamaño, está en {@code docs/incorporacion.md}.
 */
public final class TrafficFeeds implements TrafficSource, AutoCloseable {

    /** Registro de la clase. */
    private static final Logger log = LoggerFactory.getLogger(TrafficFeeds.class);
    /** Raíz de las publicaciones DATEX II 3.7 del Punto de Acceso Nacional. */
    private static final String NAP = "https://nap.dgt.es/datex2/v3/dgt/";
    /** Fuentes que aportan cámaras al catálogo. */
    private static final Set<String> CAMERA_SOURCES = Set.of(CAMERAS, "sct", "euskadi", "vitoria");

    /** Antigüedad máxima de las incidencias autonómicas que no se han podido actualizar. */
    static final Duration REGIONAL_MAX_AGE = Duration.ofMinutes(30);
    /**
     * Antigüedad máxima del documento autonómico, aunque se siga descargando sin errores: si el servidor
     * sirve una y otra vez un parte viejo, deja de mostrarse.
     * Es mayor que {@link #REGIONAL_MAX_AGE} porque el Punto de Acceso Nacional republica estas fuentes con
     * 10 o 15 minutos de retraso.
     */
    static final Duration REGIONAL_MAX_DOCUMENT_AGE = Duration.ofHours(2);
    /** Distancia máxima, en PK, a la cámara junto a la que se sitúa una incidencia publicada sin coordenadas. */
    static final double LOCATE_MAX_KM = 2;
    /** Margen, en km, para considerar que una incidencia autonómica es la misma que una de la DGT. */
    static final double DUPLICATE_MARGIN_KM = 0.5;

    /**
     * Analizador de una publicación.
     *
     * @param <T> tipo de los elementos
     */
    @FunctionalInterface
    interface Parser<T> {
        /**
         * Interpreta el contenido descargado.
         *
         * @param in contenido
         * @return los elementos y la fecha de publicación
         * @throws Exception si el contenido no es válido
         */
        Batch<T> parse(InputStream in) throws Exception;
    }

    /**
     * Descarga e interpreta una fuente completa (puede hacer varias peticiones, como un catálogo paginado).
     *
     * @param <T> tipo de los elementos
     */
    @FunctionalInterface
    interface Loader<T> {
        /**
         * Descarga e interpreta la fuente.
         *
         * @return los elementos y la fecha de publicación
         * @throws Exception si la descarga falla o el contenido no es válido
         */
        Batch<T> load() throws Exception;
    }

    /**
     * Incidencias de una fuente autonómica.
     *
     * @param rows      incidencias vigentes en la última lectura correcta
     * @param loaded    cuándo se leyeron (último contacto correcto con la fuente)
     * @param published fecha de publicación del documento, o {@code null} si no la indica
     */
    record RegionalPart(List<Incident> rows, Instant loaded, Instant published) {

        /**
         * {@code true} si ya no se deben mostrar: llevan más de {@link #REGIONAL_MAX_AGE} sin poder
         * actualizarse, o el documento tiene más de {@link #REGIONAL_MAX_DOCUMENT_AGE}.
         *
         * @param now instante actual
         * @return {@code true} si han caducado
         */
        boolean expired(Instant now) {
            return loaded.isBefore(now.minus(REGIONAL_MAX_AGE))
                    || published != null && published.isBefore(now.minus(REGIONAL_MAX_DOCUMENT_AGE));
        }
    }

    /** Cliente HTTP de las descargas. */
    private final HttpFetcher http;
    /** Configuración del bot: URL, intervalos y fuentes activadas. */
    private final Properties config;
    /** Ejecutor de las descargas; los hilos virtuales permiten que una fuente lenta no retrase a las demás. */
    private final ScheduledExecutorService scheduler =
            Executors.newScheduledThreadPool(8, Thread.ofVirtual().name("feed-", 0).factory());
    /** Tarea de descarga de cada fuente, para {@link #refresh()}. */
    private final Map<String, Runnable> jobs = new LinkedHashMap<>();
    /** Estado de cada fuente. */
    private final Map<String, FeedStatus> statuses = new ConcurrentHashMap<>();
    /** Último aviso registrado de cada fuente mientras dura su fallo ({@link #warnOnce}). */
    private final Map<String, String> warnings = new ConcurrentHashMap<>();
    /** Cámaras de cada fuente, que se combinan en un único catálogo. Protegido por {@code this}. */
    private final Map<String, List<Camera>> cameraParts = new HashMap<>();
    /** Incidencias de la DGT de la última lectura correcta. Protegido por {@code this}. */
    private List<Incident> dgtIncidents = List.of();
    /** Fecha de publicación del parte de la DGT, o {@code null}. Protegido por {@code this}. */
    private Instant dgtPublished;
    /** Revisión del parte combinado: aumenta cada vez que cambia su contenido. */
    private volatile long revision;
    /** Incidencias de cada fuente autonómica. Protegido por {@code this}. */
    private final Map<String, RegionalPart> regionalIncidents = new HashMap<>();

    /** Catálogo vigente (inmutable). */
    private volatile CameraCatalog catalog = CameraCatalog.empty();
    /**
     * Parte de incidencias vigente: lista, fecha, índices y equivalencias en un solo objeto inmutable, que se
     * sustituye de una vez.
     */
    private volatile Report report = new Report(IncidentIndex.empty(), List.of(), Map.of());
    /** Índice espacial de los paneles. */
    private volatile GeoGrid<Panel> panelGrid = GeoGrid.empty();
    /** Mensaje activo de cada panel, por identificador. */
    private volatile Map<String, String> panelTexts = Map.of();

    /**
     * Crea el gestor de fuentes; no descarga nada hasta llamar a {@link #start()}.
     *
     * @param http   cliente HTTP compartido
     * @param config configuración: URL e intervalo de cada fuente ({@code <fuente>.url},
     * {@code <fuente>.refresh.seconds}) y fuentes autonómicas ({@code sct.enabled} y {@code euskadi.enabled},
     * activadas si no se indica otra cosa; {@code vitoria.enabled}, desactivada)
     */
    public TrafficFeeds(HttpFetcher http, Properties config) {
        this.http = http;
        this.config = config;
    }

    /** Programa todas las fuentes; la primera descarga empieza inmediatamente. */
    public void start() {
        schedule(CAMERAS, NAP + "DevicePublication/camaras_datex2_v37.xml", 10_800, DgtParsers::cameras,
                batch -> replaceCameras(CAMERAS, batch.rows()));
        schedule(INCIDENTS, NAP + "SituationPublication/datex2_v37.xml", 180,
                in -> DgtParsers.incidents(in, Instant.now()),
                batch -> replaceDgtIncidents(batch.rows(), published(batch)));
        schedule("panel.locations", NAP + "DevicePublication/vms_datex2_v37.xml", 10_800, DgtParsers::panels,
                batch -> panelGrid = new GeoGrid<>(batch.rows()));
        schedule(PANELS, NAP + "VmsPublication/datex2_v37.xml", 180, DgtParsers::panelMessages, batch -> {
            var texts = new HashMap<String, String>();
            batch.rows().stream().filter(r -> !r.text().isEmpty()).forEach(r -> texts.put(r.id(), r.text()));
            panelTexts = Map.copyOf(texts);
        });
        if (enabled("sct.enabled", true)) {
            schedule("sct", RegionalParsers.SCT_URL, 10_800, RegionalParsers::sct, batch -> replaceCameras("sct", batch.rows()));
            String url = config.getProperty(SCT_INCIDENTS + ".url", LiveIncidents.CATALONIA_URL);
            scheduleRegionalIncidents(SCT_INCIDENTS, () -> {
                // Con su fecha (Last-Modified): si el fichero se congela, se usa la copia de la DGT.
                var file = http.getIfChanged(url, null, null, (int) HttpFetcher.MAX_FEED_BYTES);
                return LiveIncidents.catalan(new ByteArrayInputStream(file.body()),
                        LiveIncidents.catalanDate(file.lastModified()));
            }, RegionalIncidents.SCT_URL,
                    in -> RegionalIncidents.parse(in, Instant.now(), RegionalIncidents.SCT_SOURCE, false));
        }
        if (enabled("euskadi.enabled", true)) {
            String url = config.getProperty("euskadi.url", RegionalParsers.EUSKADI_URL);
            scheduleLoader("euskadi", 10_800,
                    () -> RegionalParsers.euskadi(page -> http.get(url + "?_page=" + page)),
                    batch -> replaceCameras("euskadi", batch.rows()));
            String live = config.getProperty(EUSKADI_INCIDENTS + ".url", LiveIncidents.BASQUE_URL);
            scheduleRegionalIncidents(EUSKADI_INCIDENTS,
                    () -> read(live, in -> LiveIncidents.basque(in, Instant.now())), RegionalIncidents.EUSKADI_URL,
                    in -> RegionalIncidents.parse(in, Instant.now(), RegionalIncidents.EUSKADI_SOURCE, true));
        }
        // Retira las incidencias autonómicas caducadas aunque ninguna otra fuente se actualice.
        scheduler.scheduleWithFixedDelay(() -> {
            // Un error no puede escapar: cancelaría en silencio la tarea periódica (véase scheduleLoader).
            try {
                expireRegionalIncidents();
            } catch (RuntimeException e) {
                log.warn("No se pudieron retirar las incidencias autonómicas caducadas: {}", e.toString());
            }
        }, 1, 1, TimeUnit.MINUTES);
        if (enabled("vitoria.enabled", false)) {
            schedule("vitoria", RegionalParsers.VITORIA_URL, 10_800, RegionalParsers::vitoria,
                    batch -> replaceCameras("vitoria", batch.rows()));
        }
    }

    /**
     * Sustituye las cámaras de una fuente y reconstruye el catálogo con las de todas las fuentes.
     * El catálogo nuevo se publica de una vez, de modo que las consultas en curso nunca ven un catálogo a
     * medio construir.
     * Las cámaras cuya imagen no está en un servidor conocido se descartan ({@link TrustedHosts}).
     *
     * @param source nombre de la fuente
     * @param rows cámaras leídas
     */
    synchronized void replaceCameras(String source, List<Camera> rows) {
        var trusted = rows.stream().filter(c -> TrustedHosts.allows(c.imageUrl())).toList();
        if (trusted.size() < rows.size()) {
            log.warn("Fuente {}: se descartan {} cámaras con la imagen en un servidor desconocido", source,
                    rows.size() - trusted.size());
        }
        requirePlausible(source, cameraParts.getOrDefault(source, List.of()).size(), trusted.size());
        var parts = new HashMap<>(cameraParts);
        parts.put(source, trusted);
        var all = new ArrayList<Camera>();
        parts.values().forEach(all::addAll);
        catalog = new CameraCatalog(all);
        cameraParts.put(source, trusted); // Solo si el catálogo se ha podido construir.
        rebuildIncidents(); // Las incidencias sin coordenadas se sitúan junto a las cámaras.
    }

    /**
     * Valor de una opción booleana de la configuración: solo {@code true} (sin distinguir mayúsculas) la
     * activa.
     *
     * @param key clave de configuración
     * @param byDefault valor si no se configura
     * @return el valor
     */
    private boolean enabled(String key, boolean byDefault) {
        return Boolean.parseBoolean(config.getProperty(key, String.valueOf(byDefault)).strip());
    }

    /**
     * Sustituye las incidencias de la DGT y publica el parte combinado.
     *
     * @param rows incidencias leídas
     * @param published fecha de publicación del parte, o {@code null}
     */
    synchronized void replaceDgtIncidents(List<Incident> rows, Instant published) {
        dgtIncidents = rows;
        dgtPublished = published;
        rebuildIncidents();
    }

    /**
     * Sustituye las incidencias de una fuente autonómica y publica el parte combinado.
     *
     * @param source nombre de la fuente ({@link #SCT_INCIDENTS} o {@link #EUSKADI_INCIDENTS})
     * @param rows incidencias leídas
     * @param published fecha de publicación del documento, o {@code null}
     */
    synchronized void replaceRegionalIncidents(String source, List<Incident> rows, Instant published) {
        regionalIncidents.put(source, new RegionalPart(rows, Instant.now(), published));
        rebuildIncidents();
    }

    /** Retira del parte las incidencias autonómicas caducadas ({@link RegionalPart#expired(Instant)}). */
    private synchronized void expireRegionalIncidents() {
        Instant now = Instant.now();
        boolean removed = regionalIncidents.entrySet().removeIf(e -> {
            boolean expired = e.getValue().expired(now);
            if (expired) {
                log.warn("Fuente {}: sus incidencias se retiran hasta que se actualice (leídas a las {})", e.getKey(),
                        e.getValue().loaded());
            }
            return expired;
        });
        if (removed) {
            rebuildIncidents();
        }
    }

    /**
     * Combina las incidencias de todas las fuentes en un parte nuevo y lo publica de una vez.
     * La fecha del parte es la de la DGT: es la que se muestra.
     * Si el contenido (también el de las autonómicas que repiten una de la DGT, que cuentan para los avisos
     * si la DGT caduca) o la fecha de la DGT cambian, aumenta la {@link #incidentsRevision() revisión}.
     */
    private synchronized void rebuildIncidents() {
        var regional = new ArrayList<Incident>();
        Instant now = Instant.now();
        regionalIncidents.values().stream().filter(part -> !part.expired(now))
                .forEach(part -> regional.addAll(part.rows()));
        var merged = merge(dgtIncidents, regional, catalog);
        Report old = report;
        boolean changed = !merged.all().equals(old.index().all()) || !merged.regional().equals(old.regional())
                || !Objects.equals(dgtPublished, old.index().published());
        report = new Report(new IncidentIndex(merged.all(), dgtPublished), merged.regional(), merged.sameAs());
        // La revisión sube después de publicar el parte: quien lea la nueva ya encuentra el parte que le
        // corresponde.
        if (changed) {
            revision++;
        }
    }

    /**
     * Parte publicado.
     *
     * @param index    incidencias combinadas, con la fecha del parte de la DGT
     * @param regional todas las autonómicas vigentes, también las que repiten una de la DGT
     * @param sameAs   identificadores de la misma incidencia en la otra fuente, en los dos sentidos
     */
    private record Report(IncidentIndex index, List<Incident> regional, Map<String, Set<String>> sameAs) {
    }

    /**
     * Resultado de combinar las fuentes.
     *
     * @param all      parte combinado: las de la DGT y las autonómicas que no repiten ninguna
     * @param regional todas las autonómicas, situadas, también las repetidas
     * @param sameAs   para cada incidencia repetida, los identificadores de sus equivalentes en la otra
     * fuente
     */
    record Combined(List<Incident> all, List<Incident> regional, Map<String, Set<String>> sameAs) {
    }

    /**
     * Combina las fuentes: las incidencias de la DGT y las autonómicas que no repiten ninguna de ellas (la
     * DGT publica algunas de Cataluña).
     * Las autonómicas sin coordenadas se sitúan junto a la cámara de su carretera con el PK más próximo, si
     * está a {@link #LOCATE_MAX_KM} o menos.
     * Además conserva todas las autonómicas y qué incidencias de una fuente repiten las de la otra: si el
     * parte de la DGT caduca, sus incidencias dejan de avisarse, pero las autonómicas que las repetían siguen
     * vigentes y deben poder avisarse (sin repetir lo ya avisado con el otro identificador).
     *
     * @param dgt incidencias de la DGT
     * @param regional incidencias autonómicas
     * @param cameras catálogo, para situar las que no tienen coordenadas
     * @return el parte combinado, todas las autonómicas y las equivalencias
     */
    static Combined merge(List<Incident> dgt, List<Incident> regional, CameraCatalog cameras) {
        var all = new ArrayList<Incident>(dgt);
        var located = new ArrayList<Incident>(regional.size());
        var sameAs = new HashMap<String, Set<String>>();
        var dgtByRoad = new HashMap<String, List<Incident>>();
        dgt.forEach(i -> dgtByRoad.computeIfAbsent(Roads.key(i.road()), k -> new ArrayList<>()).add(i));
        for (Incident incident : regional) {
            Incident placed = locate(incident, cameras);
            located.add(placed);
            var twins = dgtByRoad.getOrDefault(Roads.key(incident.road()), List.of()).stream()
                    .filter(d -> sameIncident(d, incident)).toList();
            if (twins.isEmpty()) {
                all.add(placed);
            }
            for (Incident twin : twins) {
                sameAs.computeIfAbsent(twin.id(), k -> new HashSet<>()).add(incident.id());
                sameAs.computeIfAbsent(incident.id(), k -> new HashSet<>()).add(twin.id());
            }
        }
        sameAs.replaceAll((k, v) -> Set.copyOf(v));
        return new Combined(List.copyOf(all), List.copyOf(located), Map.copyOf(sameAs));
    }

    /**
     * Dos incidencias de la misma carretera y categoría cuyos tramos se solapan (con un margen pequeño) y
     * cuyos sentidos no se contradicen: un accidente en sentido creciente y otro en decreciente en el mismo
     * PK son dos accidentes.
     *
     * @param a una incidencia
     * @param b la otra
     * @return {@code true} si son la misma
     */
    static boolean sameIncident(Incident a, Incident b) {
        if (a.type() != b.type() || !Double.isFinite(a.fromPk()) || !Double.isFinite(b.fromPk())
                || opposite(a.direction(), b.direction())) {
            return false;
        }
        return a.lowPk() <= b.highPk() + DUPLICATE_MARGIN_KM && b.lowPk() <= a.highPk() + DUPLICATE_MARGIN_KM;
    }

    /**
     * Sentidos conocidos e incompatibles: uno creciente y otro decreciente.
     *
     * @param a un sentido
     * @param b el otro
     * @return {@code true} si se contradicen
     */
    private static boolean opposite(Direction a, Direction b) {
        return a == Direction.UP && b == Direction.DOWN || a == Direction.DOWN && b == Direction.UP;
    }

    /**
     * Sitúa una incidencia publicada sin coordenadas junto a la cámara de su carretera con el PK más próximo.
     * Si no hay ninguna a {@link #LOCATE_MAX_KM} o menos, se deja sin posición: se seguirá encontrando por
     * carretera y PK.
     *
     * @param i incidencia
     * @param cameras catálogo de cámaras
     * @return la incidencia situada, o la misma si no se puede situar
     */
    static Incident locate(Incident i, CameraCatalog cameras) {
        if (i.point() != null || !Double.isFinite(i.fromPk()) || i.road().isBlank()) {
            return i;
        }
        double pk = (i.lowPk() + i.highPk()) / 2;
        return cameras.closestByPk(i.road(), pk, Direction.BOTH).stream()
                .filter(c -> Math.abs(c.pk() - pk) <= LOCATE_MAX_KM + (i.highPk() - i.lowPk()) / 2)
                .findFirst()
                .map(c -> new Incident(i.id(), i.road(), i.fromPk(), i.toPk(), i.direction(), c.point(),
                        i.municipality(), i.province(), i.type(), i.details(), i.severity(), i.start(), i.end(),
                        i.comment(), i.source()))
                .orElse(i);
    }

    /**
     * Rechaza un catálogo de cámaras que llega vacío cuando el anterior no lo estaba.
     * El inventario de cámaras cambia poco; si desaparece entero, lo más probable es un fallo de la fuente,
     * no que se hayan retirado todas.
     * Al lanzar la excepción se conserva el catálogo anterior y la fuente queda marcada con error en
     * {@code /stats}.
     *
     * @param source nombre de la fuente
     * @param previous número de cámaras del catálogo anterior
     * @param current número de cámaras del catálogo nuevo
     * @throws IllegalStateException si el catálogo nuevo está vacío y el anterior no
     */
    static void requirePlausible(String source, int previous, int current) {
        if (current == 0 && previous > 0) {
            throw new IllegalStateException("La fuente " + source + " no devolvió ninguna cámara (antes había "
                    + previous + "); se conserva el catálogo anterior");
        }
    }

    /**
     * Programa la descarga periódica de una fuente.
     *
     * @param <T> tipo de los elementos
     * @param name           nombre de la fuente (estado en {@code /stats} y prefijo de su configuración)
     * @param defaultUrl     URL si no se configura otra
     * @param defaultSeconds intervalo entre descargas si no se configura otro (mínimo 60 s)
     * @param parser         interpreta el documento descargado
     * @param publish        publica el lote interpretado (solo se llama si la lectura fue correcta)
     */
    private <T> void schedule(String name, String defaultUrl, int defaultSeconds, Parser<T> parser,
            Consumer<Batch<T>> publish) {
        String url = config.getProperty(name + ".url", defaultUrl);
        scheduleLoader(name, defaultSeconds, () -> read(url, parser), publish);
    }

    /**
     * Descarga e interpreta un documento.
     *
     * @param <T> tipo de los elementos
     * @param url dirección
     * @param parser interpreta el documento
     * @return los elementos y la fecha de publicación
     * @throws Exception si la descarga falla o el contenido no es válido
     */
    private <T> Batch<T> read(String url, Parser<T> parser) throws Exception {
        try (InputStream body = http.get(url)) {
            return parser.parse(body);
        }
    }

    /**
     * Programa las incidencias de una fuente autonómica, cada 3 minutos: las de su organismo o, si fallan o
     * no están al día, la copia de la DGT (configurable con {@code <fuente>.backup.url}).
     *
     * @param name nombre de la fuente
     * @param direct lectura del organismo
     * @param backupUrl dirección de la copia de la DGT si no se configura otra
     * @param backup interpreta la copia de la DGT
     */
    private void scheduleRegionalIncidents(String name, Loader<Incident> direct, String backupUrl,
            Parser<Incident> backup) {
        String url = config.getProperty(name + ".backup.url", backupUrl);
        scheduleLoader(name, 180, () -> upToDate(name, direct, () -> read(url, backup)),
                batch -> replaceRegionalIncidents(name, batch.rows(), batch.published()));
    }

    /**
     * Lee la fuente directa o, si falla o no está al día, la de respaldo.
     *
     * @param name nombre de la fuente, para el registro
     * @param direct fuente directa
     * @param backup fuente de respaldo
     * @return las incidencias de la primera que está al día
     * @throws Exception el error de la fuente directa, si la de respaldo tampoco sirve
     */
    private Batch<Incident> upToDate(String name, Loader<Incident> direct, Loader<Incident> backup) throws Exception {
        String key = name + ".backup";
        try {
            var batch = requireCurrent(direct.load());
            warnings.remove(key);
            return batch;
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            Batch<Incident> copy;
            try {
                copy = requireCurrent(backup.load());
            } catch (InterruptedException interrupted) {
                throw interrupted;
            } catch (Exception other) {
                e.addSuppressed(other);
                throw e;
            }
            warnOnce(key, "Fuente " + name + ": se usa la copia de la DGT (" + e.getMessage() + ")");
            return copy;
        }
    }

    /**
     * Rechaza un documento de hace más de {@link #REGIONAL_MAX_DOCUMENT_AGE}, aunque se descargue bien.
     *
     * @param <T> tipo de los elementos
     * @param batch documento leído
     * @return el mismo documento
     * @throws IOException si es demasiado antiguo
     */
    private static <T> Batch<T> requireCurrent(Batch<T> batch) throws IOException {
        Instant published = batch.published();
        if (published != null && published.isBefore(Instant.now().minus(REGIONAL_MAX_DOCUMENT_AGE))) {
            throw new IOException("Datos sin actualizar desde " + published);
        }
        return batch;
    }

    /**
     * Registra un aviso solo si es distinto del último de la misma clave: un fallo que dura horas se repite
     * en cada descarga.
     *
     * @param key fuente a la que se refiere
     * @param message aviso
     */
    private void warnOnce(String key, String message) {
        if (!message.equals(warnings.put(key, message))) {
            log.warn(message);
        }
    }

    /**
     * Programa la descarga periódica de una fuente que se lee con su propio procedimiento.
     *
     * @param <T> tipo de los elementos
     * @param name           nombre de la fuente (estado en {@code /stats} y prefijo de su configuración)
     * @param defaultSeconds intervalo entre descargas si no se configura otro (mínimo 60 s)
     * @param loader         descarga e interpreta la fuente
     * @param publish        publica el lote interpretado (solo se llama si la lectura fue correcta)
     */
    private <T> void scheduleLoader(String name, int defaultSeconds, Loader<T> loader, Consumer<Batch<T>> publish) {
        int seconds = Math.max(60, Integer.parseInt(config.getProperty(name + ".refresh.seconds", "" + defaultSeconds)));
        var running = new AtomicBoolean();
        statuses.put(name, new FeedStatus(name, false, 0, null, "pendiente"));
        Runnable job = () -> {
            if (!running.compareAndSet(false, true)) {
                return;
            }
            long begin = System.nanoTime();
            try {
                var batch = loader.load();
                publish.accept(batch);
                Instant published = published(batch);
                statuses.put(name, new FeedStatus(name, true, batch.rows().size(), published, ""));
                warnings.remove(name);
                log.info("Fuente {}: {} registros ({} ms)", name, batch.rows().size(),
                        (System.nanoTime() - begin) / 1_000_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception | Error e) {
                // También los Error (un documento enorme que agota la memoria, por ejemplo): si escapan,
                // scheduleWithFixedDelay cancela la tarea sin registrar nada y la fuente deja de actualizarse
                // para siempre.
                // Al deshacerse la pila se libera lo que ocupaba el documento y el siguiente intento es
                // viable.
                var previous = statuses.get(name);
                statuses.put(name, new FeedStatus(name, false, previous.records(), previous.updated(),
                        e.getClass().getSimpleName() + ": " + e.getMessage()));
                warnOnce(name, "Fuente " + name + ": no se pudo actualizar (" + e.getClass().getSimpleName() + ": "
                        + e.getMessage() + "). Se mantienen los últimos datos válidos.");
            } finally {
                running.set(false);
            }
        };
        jobs.put(name, job);
        scheduler.scheduleWithFixedDelay(job, 0, seconds, TimeUnit.SECONDS);
    }

    /**
     * Fecha de publicación de un lote, o el momento actual si la fuente no la publica.
     *
     * @param batch lote leído
     * @return la fecha
     */
    private static Instant published(Batch<?> batch) {
        return batch.published() == null ? Instant.now() : batch.published();
    }

    @Override
    public void refresh() {
        jobs.values().forEach(scheduler::execute);
    }

    @Override
    public CameraCatalog cameras() {
        return catalog;
    }

    @Override
    public Set<String> pendingCameraSources() {
        // Solo las activas: las demás no tienen estado.
        return CAMERA_SOURCES.stream().filter(statuses::containsKey)
                .filter(name -> statuses.get(name).updated() == null).collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public long incidentsRevision() {
        return revision;
    }

    /**
     * En Cataluña y el País Vasco, la última lectura correcta de su organismo (no la fecha de su documento,
     * que el Punto de Acceso Nacional republica con 10 o 15 minutos de retraso y haría parecer
     * desactualizados unos datos recién leídos).
     * {@code null} si su fuente está desactivada o caducada.
     */
    @Override
    public synchronized Instant incidentsUpdated(Region region) {
        if (region == null) {
            return updated(INCIDENTS);
        }
        RegionalPart part = regionalIncidents.get(region == Region.CATALONIA ? SCT_INCIDENTS : EUSKADI_INCIDENTS);
        return part == null || part.expired(Instant.now()) ? null : part.loaded();
    }

    /**
     * En Cataluña y el País Vasco, la fecha del documento de su organismo si la indica (si no, la de la
     * última lectura); {@code null} si su fuente está desactivada o caducada.
     */
    @Override
    public synchronized Instant incidentsPublished(Region region) {
        if (region == null) {
            return updated(INCIDENTS);
        }
        RegionalPart part = regionalIncidents.get(region == Region.CATALONIA ? SCT_INCIDENTS : EUSKADI_INCIDENTS);
        if (part == null || part.expired(Instant.now())) {
            return null;
        }
        return part.published() != null && part.published().isBefore(part.loaded()) ? part.published() : part.loaded();
    }

    @Override
    public Instant incidentPublished(Incident incident) {
        return switch (incident.source()) {
            case RegionalIncidents.SCT_SOURCE -> incidentsPublished(Region.CATALONIA);
            case RegionalIncidents.EUSKADI_SOURCE -> incidentsPublished(Region.BASQUE_COUNTRY);
            default -> updated(INCIDENTS);
        };
    }

    /**
     * Las incidencias autonómicas del parte siempre son actuales: las caducadas se retiran.
     * Las de la DGT lo son si su parte tiene {@code maxAge} o menos.
     */
    @Override
    public boolean current(Incident incident, Instant now, Duration maxAge) {
        if (!TrafficSource.DGT.equals(incident.source())) {
            return true;
        }
        return dgtCurrent(report, now, maxAge);
    }

    /**
     * {@code true} si el parte de la DGT tiene {@code maxAge} o menos.
     *
     * @param report parte publicado
     * @param now instante actual
     * @param maxAge antigüedad máxima admitida
     * @return {@code true} si está al día
     */
    private static boolean dgtCurrent(Report report, Instant now, Duration maxAge) {
        Instant published = report.index().published();
        return published != null && !published.isBefore(now.minus(maxAge));
    }

    /**
     * Con el parte de la DGT actual, todo el parte; si ha caducado, solo las autonómicas, incluidas las que
     * repetían una de la DGT (que en el parte combinado quedaban ocultas tras la versión de la DGT, ahora
     * caducada).
     */
    @Override
    public List<Incident> currentIncidents(Instant now, Duration maxAge) {
        Report r = report;
        return dgtCurrent(r, now, maxAge) ? r.index().all() : r.regional();
    }

    @Override
    public Set<String> sameAs(Incident incident) {
        return report.sameAs().getOrDefault(incident.id(), Set.of());
    }

    @Override
    public List<Incident> incidents() {
        return report.index().all();
    }

    @Override
    public List<Incident> incidentsOnRoad(String roadKey) {
        return report.index().onRoad(roadKey);
    }

    @Override
    public List<Incident> incidentsNear(GeoPoint point, double radiusKm) {
        return report.index().near(point, radiusKm);
    }

    @Override
    public List<PanelMessage> panelsNear(GeoPoint point, double radiusKm, int limit) {
        var texts = panelTexts;
        return panelGrid.near(point, radiusKm, p -> texts.containsKey(p.id())).stream()
                .limit(limit)
                .map(p -> new PanelMessage(p.road(), p.pk(),
                        p.direction() == Direction.UNKNOWN ? "" : p.direction().name(),
                        point.distanceKm(p.point()), texts.get(p.id())))
                .toList();
    }

    @Override
    public Instant updated(String source) {
        if (INCIDENTS.equals(source) && report.index().published() != null) {
            return report.index().published(); // La misma fecha que la lista y los índices que se consultan.
        }
        FeedStatus status = statuses.get(source);
        return status == null ? null : status.updated();
    }

    @Override
    public Map<String, FeedStatus> status() {
        return new TreeMap<>(statuses);
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
