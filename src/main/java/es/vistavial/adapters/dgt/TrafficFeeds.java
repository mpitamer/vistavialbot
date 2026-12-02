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
import es.vistavial.ports.TrafficSource;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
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
 * Descarga periódicamente las publicaciones de la DGT (y, opcionalmente, las autonómicas) y las mantiene en memoria.
 *
 * <p>Si una actualización falla, se conserva la última versión válida y se registra el error; el bot sigue funcionando
 * e informa de la antigüedad de los datos.
 */
public final class TrafficFeeds implements TrafficSource, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(TrafficFeeds.class);
    /** Raíz de las publicaciones DATEX II 3.7 del Punto de Acceso Nacional. */
    private static final String NAP = "https://nap.dgt.es/datex2/v3/dgt/";

    /** Analizador de una publicación. */
    @FunctionalInterface
    interface Parser<T> {
        Batch<T> parse(InputStream in) throws Exception;
    }

    private final HttpFetcher http;
    private final Properties config;
    /** Ejecutor de las descargas; los hilos virtuales permiten que una fuente lenta no retrase a las demás. */
    private final ScheduledExecutorService scheduler =
            Executors.newScheduledThreadPool(8, Thread.ofVirtual().name("feed-", 0).factory());
    /** Tarea de descarga de cada fuente, para {@link #refresh()}. */
    private final Map<String, Runnable> jobs = new LinkedHashMap<>();
    /** Estado de cada fuente. */
    private final Map<String, FeedStatus> statuses = new ConcurrentHashMap<>();
    /** Cámaras de cada fuente, que se combinan en un único catálogo. Protegido por {@code this}. */
    private final Map<String, List<Camera>> cameraParts = new HashMap<>();

    /** Catálogo vigente (inmutable). */
    private volatile CameraCatalog catalog = CameraCatalog.empty();
    /**
     * Parte de incidencias vigente: lista, fecha e índices en un solo objeto inmutable, que se sustituye de una vez.
     */
    private volatile IncidentIndex incidentIndex = IncidentIndex.empty();
    /** Índice espacial de los paneles. */
    private volatile GeoGrid<Panel> panelGrid = GeoGrid.empty();
    /** Mensaje activo de cada panel, por identificador. */
    private volatile Map<String, String> panelTexts = Map.of();

    /**
     * Crea el gestor de fuentes; no descarga nada hasta llamar a {@link #start()}.
     *
     * @param http   cliente HTTP compartido
     * @param config configuración: URL e intervalo de cada fuente ({@code <fuente>.url},
     * {@code <fuente>.refresh.seconds}) y fuentes opcionales ({@code sct.enabled}, {@code vitoria.enabled})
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
                batch -> incidentIndex = new IncidentIndex(batch.rows(), published(batch)));
        schedule("panel.locations", NAP + "DevicePublication/vms_datex2_v37.xml", 10_800, DgtParsers::panels,
                batch -> panelGrid = new GeoGrid<>(batch.rows()));
        schedule(PANELS, NAP + "VmsPublication/datex2_v37.xml", 180, DgtParsers::panelMessages, batch -> {
            var texts = new HashMap<String, String>();
            batch.rows().stream().filter(r -> !r.text().isEmpty()).forEach(r -> texts.put(r.id(), r.text()));
            panelTexts = Map.copyOf(texts);
        });
        if (Boolean.parseBoolean(config.getProperty("sct.enabled", "false"))) {
            schedule("sct", RegionalParsers.SCT_URL, 10_800, RegionalParsers::sct, batch -> replaceCameras("sct", batch.rows()));
        }
        if (Boolean.parseBoolean(config.getProperty("vitoria.enabled", config.getProperty("euskadi.enabled", "false")))) {
            schedule("vitoria", RegionalParsers.VITORIA_URL, 10_800, RegionalParsers::vitoria,
                    batch -> replaceCameras("vitoria", batch.rows()));
        }
    }

    /**
     * Sustituye las cámaras de una fuente y reconstruye el catálogo con las de todas las fuentes. El catálogo nuevo se
     * publica de una vez, de modo que las consultas en curso nunca ven un catálogo a medio construir.
     */
    private synchronized void replaceCameras(String source, List<Camera> rows) {
        requirePlausible(source, cameraParts.getOrDefault(source, List.of()).size(), rows.size());
        cameraParts.put(source, rows);
        var all = new ArrayList<Camera>();
        cameraParts.values().forEach(all::addAll);
        catalog = new CameraCatalog(all);
    }

    /**
     * Rechaza un catálogo de cámaras que llega vacío cuando el anterior no lo estaba. El inventario de cámaras cambia
     * poco; si desaparece entero, lo más probable es un fallo de la fuente, no que se hayan retirado todas. Al lanzar
     * la excepción se conserva el catálogo anterior y la fuente queda marcada con error en {@code /stats}.
     *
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
     * @param name           nombre de la fuente (estado en {@code /stats} y prefijo de su configuración)
     * @param defaultUrl     URL si no se configura otra
     * @param defaultSeconds intervalo entre descargas si no se configura otro (mínimo 60 s)
     * @param parser         interpreta el documento descargado
     * @param publish        publica el lote interpretado (solo se llama si la lectura fue correcta)
     */
    private <T> void schedule(String name, String defaultUrl, int defaultSeconds, Parser<T> parser,
            Consumer<Batch<T>> publish) {
        String url = config.getProperty(name + ".url", defaultUrl);
        int seconds = Math.max(60, Integer.parseInt(config.getProperty(name + ".refresh.seconds", "" + defaultSeconds)));
        var running = new AtomicBoolean();
        statuses.put(name, new FeedStatus(name, false, 0, null, "pendiente"));
        Runnable job = () -> {
            if (!running.compareAndSet(false, true)) {
                return;
            }
            long begin = System.nanoTime();
            try (InputStream body = http.get(url).body()) {
                var batch = parser.parse(body);
                publish.accept(batch);
                Instant published = published(batch);
                statuses.put(name, new FeedStatus(name, true, batch.rows().size(), published, ""));
                log.info("Fuente {}: {} registros ({} ms)", name, batch.rows().size(),
                        (System.nanoTime() - begin) / 1_000_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                var previous = statuses.get(name);
                statuses.put(name, new FeedStatus(name, false, previous.records(), previous.updated(),
                        e.getClass().getSimpleName() + ": " + e.getMessage()));
                log.warn("Fuente {}: no se pudo actualizar ({}: {}). Se mantienen los últimos datos válidos.", name,
                        e.getClass().getSimpleName(), e.getMessage());
            } finally {
                running.set(false);
            }
        };
        jobs.put(name, job);
        scheduler.scheduleWithFixedDelay(job, 0, seconds, TimeUnit.SECONDS);
    }

    /** Fecha de publicación de un lote, o el momento actual si la fuente no la publica. */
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
    public List<Incident> incidents() {
        return incidentIndex.all();
    }

    @Override
    public List<Incident> incidentsOnRoad(String roadKey) {
        return incidentIndex.onRoad(roadKey);
    }

    @Override
    public List<Incident> incidentsNear(GeoPoint point, double radiusKm) {
        return incidentIndex.near(point, radiusKm);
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
        if (INCIDENTS.equals(source) && incidentIndex.published() != null) {
            return incidentIndex.published(); // La misma fecha que la lista y los índices que se consultan.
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
