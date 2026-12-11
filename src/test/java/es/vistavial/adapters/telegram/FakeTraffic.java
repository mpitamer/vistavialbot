/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.application.CameraCatalog;
import es.vistavial.application.GeoGrid;
import es.vistavial.domain.Camera;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.ports.ImageProvider;
import es.vistavial.ports.TrafficSource;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/** Fuente de tráfico e imágenes en memoria para las pruebas. */
final class FakeTraffic implements TrafficSource, ImageProvider {

    volatile CameraCatalog catalog;
    volatile List<Incident> incidents;
    volatile Instant updated;
    final Set<String> broken = new CopyOnWriteArraySet<>();

    /**
     * Crea las fuentes simuladas.
     *
     * @param updated fecha del parte de incidencias (también la de las imágenes)
     */
    FakeTraffic(List<Camera> cameras, List<Incident> incidents, Instant updated) {
        this.catalog = new CameraCatalog(cameras);
        this.incidents = incidents;
        this.updated = updated;
    }

    /** Revisión del parte; con {@code -1}, la de por defecto (la fecha del parte). */
    volatile long revision = -1;

    @Override
    public CameraCatalog cameras() {
        return catalog;
    }

    /** Lectura de las fuentes de Cataluña y el País Vasco; con {@code null}, la fecha del parte. */
    volatile Instant regionalUpdated;

    @Override
    public Instant incidentsUpdated(es.vistavial.domain.Region region) {
        return region != null && regionalUpdated != null ? regionalUpdated : updated;
    }

    @Override
    public long incidentsRevision() {
        return revision >= 0 ? revision : TrafficSource.super.incidentsRevision();
    }

    /** Como el parte real: las autonómicas presentes son actuales; las de la DGT, según la fecha de su parte. */
    @Override
    public boolean current(Incident incident, Instant now, java.time.Duration maxAge) {
        return !DGT.equals(incident.source()) || TrafficSource.super.current(incident, now, maxAge);
    }

    @Override
    public List<Incident> incidents() {
        return incidents;
    }

    /**
     * Todas las autonómicas, también las que repiten una de la DGT, que se usan para avisar si el parte de la
     * DGT ha caducado (como el parte real); con {@code null}, las del parte filtradas por {@link #current}.
     */
    volatile List<Incident> regional;
    /** Identificadores de la misma incidencia en la otra fuente. */
    volatile Map<String, Set<String>> twins = Map.of();

    @Override
    public List<Incident> currentIncidents(Instant now, java.time.Duration maxAge) {
        boolean dgtCurrent = updated != null && !updated.isBefore(now.minus(maxAge));
        return regional == null || dgtCurrent ? TrafficSource.super.currentIncidents(now, maxAge) : regional;
    }

    @Override
    public Set<String> sameAs(Incident incident) {
        return twins.getOrDefault(incident.id(), Set.of());
    }

    @Override
    public List<Incident> incidentsNear(GeoPoint point, double radiusKm) {
        return new es.vistavial.application.IncidentIndex(incidents).near(point, radiusKm);
    }

    @Override
    public List<PanelMessage> panelsNear(GeoPoint point, double radiusKm, int limit) {
        return List.of(new PanelMessage("A-6", 15, "UP", 1.4, "RETENCIONES KM 18 <PRECAUCION>"));
    }

    @Override
    public Instant updated(String source) {
        return updated;
    }

    /** Fuentes de cámaras que aún no se han leído. */
    volatile Set<String> pendingCameras = Set.of();

    @Override
    public Set<String> pendingCameraSources() {
        return pendingCameras;
    }

    @Override
    public Map<String, FeedStatus> status() {
        return Map.of(INCIDENTS, new FeedStatus(INCIDENTS, true, incidents.size(), updated, ""));
    }

    @Override
    public void refresh() {
    }

    /** Peticiones de imagen con «Actualizar» (comprobación forzada en el servidor). */
    final List<String> refreshed = new java.util.concurrent.CopyOnWriteArrayList<>();

    @Override
    public Snapshot image(Camera camera, boolean refresh) throws IOException {
        if (refresh) {
            refreshed.add(camera.id());
        }
        return image(camera);
    }

    /** Cámaras cuya imagen se devuelve como respaldo (el servidor falló al comprobarla). */
    final List<String> fallback = new java.util.concurrent.CopyOnWriteArrayList<>();

    @Override
    public Snapshot image(Camera camera) throws IOException {
        if (broken.contains(camera.id())) {
            throw new IOException("HTTP 404");
        }
        return new Snapshot(camera.id().getBytes(), updated, fallback.contains(camera.id()));
    }

    /** Cámaras cuya imagen está en caché y se serviría al momento ({@link #isFresh}). */
    final Set<String> fresh = new CopyOnWriteArraySet<>();

    @Override
    public boolean isFresh(Camera camera) {
        return fresh.contains(camera.id());
    }

    @Override
    public int cached() {
        return 0;
    }
}
