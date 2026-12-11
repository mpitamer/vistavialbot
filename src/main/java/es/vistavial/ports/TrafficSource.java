/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.ports;

import es.vistavial.application.CameraCatalog;
import es.vistavial.domain.Camera;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.domain.Region;
import es.vistavial.domain.Roads;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Datos de tráfico disponibles en memoria: cámaras, incidencias y paneles. */
public interface TrafficSource {

    /** Organismo que figura como fuente de los datos de la DGT ({@link Incident#source()}, {@link Camera#source()}). */
    String DGT = "DGT";
    /** Nombre de la fuente de cámaras de la DGT, usado en {@link #updated(String)}. */
    String CAMERAS = "cameras";
    /** Nombre de la fuente de incidencias de la DGT. */
    String INCIDENTS = "incidents";
    /** Nombre de la fuente de mensajes de paneles. */
    String PANELS = "panels";
    /** Nombre de la fuente de incidencias del Servei Català de Trànsit. */
    String SCT_INCIDENTS = "sct.incidents";
    /** Nombre de la fuente de incidencias del Gobierno Vasco. */
    String EUSKADI_INCIDENTS = "euskadi.incidents";

    /**
     * Mensaje mostrado en un panel cercano.
     *
     * @param road carretera del panel
     * @param pk punto kilométrico del panel
     * @param direction sentido de circulación al que se dirige el mensaje, tal como lo publica la fuente
     * @param distanceKm distancia en kilómetros desde el punto consultado
     * @param text mensaje que muestra el panel
     */
    record PanelMessage(String road, double pk, String direction, double distanceKm, String text) {
    }

    /**
     * Estado de una fuente para el comando de administración {@code /stats}.
     *
     * @param name nombre interno de la fuente (p. ej. {@link #INCIDENTS})
     * @param healthy {@code true} si la última descarga fue correcta
     * @param records número de elementos de la última lectura correcta
     * @param updated fecha de publicación de la última lectura correcta, o {@code null}
     * @param lastError descripción del último error, o cadena vacía si no hubo
     */
    record FeedStatus(String name, boolean healthy, int records, Instant updated, String lastError) {
    }

    /**
     * Catálogo de cámaras vigente (vacío hasta la primera descarga).
     *
     * @return el catálogo; nunca {@code null}
     */
    CameraCatalog cameras();

    /**
     * Momento al que corresponden las incidencias de una zona, para indicar su antigüedad: en Cataluña y el
     * País Vasco, la última lectura correcta de su organismo; en el resto de España (o sin zona), la fecha
     * del parte de la DGT.
     *
     * @param region comunidad con fuente propia, o {@code null}
     * @return el instante, o {@code null} si aún no hay datos de esa zona
     */
    default Instant incidentsUpdated(Region region) {
        return updated(INCIDENTS);
    }

    /**
     * Fecha de publicación de los datos de incidencias de una zona, para mostrar su antigüedad: en Cataluña y
     * el País Vasco, la de su documento si la indica (puede ser anterior a {@link #incidentsUpdated}, que es
     * cuándo se leyó); en el resto, la del parte de la DGT.
     * Por defecto, {@link #incidentsUpdated}.
     *
     * @param region comunidad con fuente propia, o {@code null}
     * @return el instante, o {@code null} si aún no hay datos de esa zona
     */
    default Instant incidentsPublished(Region region) {
        return incidentsUpdated(region);
    }

    /**
     * Fecha de publicación de los datos de una incidencia (la de su fuente), para mostrar su antigüedad.
     * Por defecto, la del parte de la DGT.
     *
     * @param incident incidencia del parte
     * @return el instante, o {@code null} si no se conoce
     */
    default Instant incidentPublished(Incident incident) {
        return updated(INCIDENTS);
    }

    /**
     * Revisión del parte de incidencias: cambia cada vez que cambia su contenido, venga el cambio de la
     * fuente que venga (la DGT, el Servei Català de Trànsit o el Gobierno Vasco).
     * Sirve para saber si hay un parte nuevo que revisar.
     * Por defecto, la fecha del parte de la DGT.
     *
     * @return un número que cambia con cada parte distinto (no tiene por qué ser consecutivo)
     */
    default long incidentsRevision() {
        Instant updated = updated(INCIDENTS);
        return updated == null ? 0 : updated.toEpochMilli();
    }

    /**
     * Indica si una incidencia del parte procede de datos actuales: su fuente se ha leído hace {@code maxAge}
     * o menos.
     * Por defecto se juzga por la fecha del parte de la DGT.
     *
     * @param incident incidencia del parte
     * @param now instante actual
     * @param maxAge antigüedad máxima admitida de su fuente
     * @return {@code true} si los datos de su fuente tienen {@code maxAge} o menos
     */
    default boolean current(Incident incident, Instant now, Duration maxAge) {
        Instant updated = updated(INCIDENTS);
        return updated != null && !updated.isBefore(now.minus(maxAge));
    }

    /**
     * Incidencias vigentes de todas las fuentes.
     *
     * @return la lista inmutable de incidencias
     */
    List<Incident> incidents();

    /**
     * Incidencias de datos actuales, para los avisos: las del parte que cumplen {@link #current}.
     * Una fuente que combina varias puede devolver otra representación de una incidencia repetida si la que
     * figura en el parte ha caducado.
     *
     * @param now instante actual
     * @param maxAge antigüedad máxima admitida de cada fuente
     * @return las incidencias que se pueden avisar
     */
    default List<Incident> currentIncidents(Instant now, Duration maxAge) {
        return incidents().stream().filter(i -> current(i, now, maxAge)).toList();
    }

    /**
     * Fuentes de cámaras activas que aún no se han leído ni una vez (por ejemplo, nada más arrancar).
     * Mientras haya alguna, que falte una cámara no significa que se haya retirado.
     *
     * @return sus nombres; vacío si están todas leídas
     */
    default Set<String> pendingCameraSources() {
        return Set.of();
    }

    /**
     * Identificadores con los que otras fuentes publican la misma incidencia (la DGT repite algunas de
     * Cataluña y el País Vasco), para no avisar dos veces de ella.
     * Por defecto, ninguno.
     *
     * @param incident incidencia del parte
     * @return los identificadores equivalentes, o un conjunto vacío
     */
    default Set<String> sameAs(Incident incident) {
        return Set.of();
    }

    /**
     * Incidencias a {@code radiusKm} o menos de {@code point}, ordenadas por distancia.
     *
     * @param point punto de referencia
     * @param radiusKm radio de búsqueda en kilómetros
     * @return las incidencias encontradas, de la más cercana a la más lejana
     */
    List<Incident> incidentsNear(GeoPoint point, double radiusKm);

    /**
     * Incidencias que afectan a una cámara: las que están a {@code radiusKm} o menos (medidos hasta su tramo)
     * y las de su misma carretera cuyo tramo de PK incluye el de la cámara, aunque la fuente no publique la
     * posición del final.
     * Ordenadas de más a menos cercana.
     *
     * @param camera cámara consultada
     * @param radiusKm radio de búsqueda en kilómetros
     * @return las incidencias que la afectan, de la más cercana a la más lejana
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

    /**
     * Incidencias de una carretera (clave de {@link Roads#key(String)}).
     *
     * @param roadKey clave normalizada de la carretera
     * @return las incidencias de esa carretera, en el orden del parte
     */
    default List<Incident> incidentsOnRoad(String roadKey) {
        return incidents().stream().filter(i -> Roads.key(i.road()).equals(roadKey)).toList();
    }

    /**
     * Paneles con mensaje activo cerca de {@code point}, ordenados por distancia.
     *
     * @param point punto de referencia
     * @param radiusKm radio de búsqueda en kilómetros
     * @param limit número máximo de paneles
     * @return los paneles encontrados, del más cercano al más lejano
     */
    List<PanelMessage> panelsNear(GeoPoint point, double radiusKm, int limit);

    /**
     * Fecha de publicación de la última actualización válida de una fuente, o {@code null}.
     *
     * @param source nombre de la fuente (p. ej. {@link #INCIDENTS})
     * @return la fecha, o {@code null} si aún no se ha leído
     */
    Instant updated(String source);

    /**
     * Estado de cada fuente, por nombre.
     *
     * @return el estado de cada fuente configurada
     */
    Map<String, FeedStatus> status();

    /** Solicita la recarga inmediata de todas las fuentes. */
    void refresh();
}
