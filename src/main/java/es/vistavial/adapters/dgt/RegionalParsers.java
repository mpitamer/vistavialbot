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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.UUID;
import javax.xml.stream.XMLStreamException;

/**
 * Cámaras de organismos autonómicos y locales que la DGT no publica (opcionales).
 *
 * <ul>
 *   <li>Servei Català de Trànsit: catálogo WFS/GML de cámaras de Cataluña.</li>
 *   <li>Ayuntamiento de Vitoria-Gasteiz: GeoJSON de cámaras urbanas.</li>
 * </ul>
 */
public final class RegionalParsers {

    /** Catálogo de cámaras del Servei Català de Trànsit. */
    public static final String SCT_URL = "https://www.gencat.cat/transit/opendata/cameres.xml";
    /** Cámaras urbanas del Ayuntamiento de Vitoria-Gasteiz. */
    public static final String VITORIA_URL = "https://www.vitoria-gasteiz.org/c11-01w/cameras?action=list&format=GEOJSON";

    private static final ObjectMapper JSON = new ObjectMapper();

    /** Clase de utilidades: no se instancia. */
    private RegionalParsers() {
    }

    /**
     * Identificador estable a partir de la URL de la imagen: estas fuentes no publican identificadores, y los favoritos
     * guardados deben seguir funcionando tras cada recarga.
     */
    private static String stableId(String prefix, String url) {
        return prefix + UUID.nameUUIDFromBytes(url.getBytes(StandardCharsets.UTF_8)).toString().substring(0, 13);
    }

    /** Catálogo GML del Servei Català de Trànsit. Las coordenadas vienen como «lon,lat». */
    public static Batch<Camera> sct(InputStream in) throws XMLStreamException {
        return DatexReader.read(in, "featureMember", "FeatureCollection", r -> {
            String[] lonLat = r.first("coordinates", "pos").strip().split("[,\\s]+");
            String url = r.first("link");
            if (lonLat.length < 2 || !url.startsWith("http")) {
                return null;
            }
            var point = new GeoPoint(DatexReader.parseNumber(lonLat[1]), DatexReader.parseNumber(lonLat[0]));
            // Algunas cámaras urbanas no indican carretera: se agrupan por municipio para que no aparezcan sin nombre.
            String road = r.first("carretera", "municipi");
            if (road.isBlank()) {
                return null;
            }
            return new Camera(stableId("sct-", url), road, r.number("pk"), Direction.UNKNOWN, point,
                    r.first("municipi"), "", url, "Servei Català de Trànsit");
        });
    }

    /** Cámaras urbanas de Vitoria-Gasteiz (GeoJSON). */
    public static Batch<Camera> vitoria(InputStream in) throws IOException {
        var cameras = new ArrayList<Camera>();
        for (JsonNode feature : JSON.readTree(in).path("features")) {
            JsonNode properties = feature.path("properties");
            JsonNode coordinates = feature.at("/geometry/coordinates");
            String url = properties.path("imagen").asText("");
            if (coordinates.size() < 2 || !url.startsWith("http")) {
                continue;
            }
            String name = properties.path("nombre").asText("").split("#")[0].strip();
            cameras.add(new Camera(stableId("vg-", url), "Vitoria-Gasteiz", Double.NaN, Direction.UNKNOWN,
                    new GeoPoint(coordinates.get(1).asDouble(), coordinates.get(0).asDouble()), name, "Álava", url,
                    "Ayuntamiento de Vitoria-Gasteiz"));
        }
        if (cameras.isEmpty()) {
            throw new IOException("GeoJSON sin cámaras");
        }
        return new Batch<>(cameras, null);
    }
}
