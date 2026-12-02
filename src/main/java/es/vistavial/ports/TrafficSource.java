/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.ports;

import es.vistavial.application.CameraCatalog;
import es.vistavial.domain.Camera;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.domain.Roads;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Datos de tráfico disponibles en memoria: cámaras, incidencias y paneles. */
public interface TrafficSource {

    /** Nombre de la fuente de cámaras de la DGT, usado en {@link #updated(String)}. */
    String CAMERAS = "cameras";
    /** Nombre de la fuente de incidencias de la DGT. */
    String INCIDENTS = "incidents";
    /** Nombre de la fuente de mensajes de paneles. */
    String PANELS = "panels";

    /** Mensaje mostrado en un panel cercano. */
    record PanelMessage(String road, double pk, String direction, double distanceKm, String text) {
    }

    /** Estado de una fuente para el comando de administración {@code /stats}. */
    record FeedStatus(String name, boolean healthy, int records, Instant updated, String lastError) {
    }

    /** Catálogo de cámaras vigente (vacío hasta la primera descarga). */
    CameraCatalog cameras();

    /** Incidencias vigentes de todas las fuentes. */
    List<Incident> incidents();

    /** Incidencias a {@code radiusKm} o menos de {@code point}, ordenadas por distancia. */
    List<Incident> incidentsNear(GeoPoint point, double radiusKm);

    /**
     * Incidencias que afectan a una cámara: las que están a {@code radiusKm} o menos (medidos hasta su tramo) y las de
     * su misma carretera cuyo tramo de PK incluye el de la cámara, aunque la fuente no publique la posición del final.
     * Ordenadas de más a menos cercana.
     */
    default List<Incident> incidentsAround(Camera camera, double radiusKm) {
        var found = new LinkedHashSet<Incident>();
        if (camera.point() != null) {
            found.addAll(incidentsNear(camera.point(), radiusKm));
        }
        if (camera.hasPk()) {
            String road = Roads.key(camera.road());
            incidentsOnRoad(road).stream().filter(i -> i.affects(road, camera.pk(), camera.pk(), 0))
                    .forEach(found::add);
        }
        return found.stream()
                .sorted(Comparator.comparingDouble(i -> camera.point() == null ? 0 : i.distanceKm(camera.point())))
                .toList();
    }

    /** Incidencias de una carretera (clave de {@link Roads#key(String)}). */
    default List<Incident> incidentsOnRoad(String roadKey) {
        return incidents().stream().filter(i -> Roads.key(i.road()).equals(roadKey)).toList();
    }

    /** Paneles con mensaje activo cerca de {@code point}, ordenados por distancia. */
    List<PanelMessage> panelsNear(GeoPoint point, double radiusKm, int limit);

    /** Fecha de publicación de la última actualización válida de una fuente, o {@code null}. */
    Instant updated(String source);

    /** Estado de cada fuente, por nombre. */
    Map<String, FeedStatus> status();

    /** Solicita la recarga inmediata de todas las fuentes. */
    void refresh();
}
