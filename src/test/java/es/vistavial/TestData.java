/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial;

import es.vistavial.domain.Camera;
import es.vistavial.domain.Direction;
import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Incident;
import es.vistavial.domain.IncidentType;
import es.vistavial.domain.Severity;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;

/** Datos de prueba compartidos. */
public final class TestData {

    /** Clase de utilidades: no se instancia. */
    private TestData() {
    }

    /** Cámara en la A-6 cerca de Madrid; cada kilómetro de PK desplaza ~1 km hacia el noroeste. */
    public static Camera camera(String id, double pk, Direction direction) {
        return new Camera(id, "A-6", pk, direction, new GeoPoint(40.42 + pk / 150, -3.70 - pk / 150),
                direction == Direction.UP ? "A CORUÑA" : "MADRID", "MADRID",
                "https://example.test/" + id + ".jpg", "DGT");
    }

    /** Incidencia de prueba de la DGT con gravedad máxima ({@code HIGHEST}), en sentido creciente, del 30/11 al 2/12. */
    public static Incident incident(String id, String road, double from, double to, IncidentType type,
            GeoPoint point) {
        return new Incident(id, road, from, to, Direction.UP, point, "LAS ROZAS DE MADRID", "MADRID", type,
                List.of(type == IncidentType.CLOSURE ? "roadClosed" : "roadworks", "rightLane"), Severity.HIGHEST,
                Instant.parse("2026-11-30T07:00:00Z"), Instant.parse("2026-12-02T17:00:00Z"), "", "DGT");
    }

    /** Fichero de {@code src/test/resources} (extractos reales de las publicaciones). */
    public static InputStream resource(String name) {
        InputStream in = TestData.class.getResourceAsStream("/datex/" + name);
        if (in == null) {
            throw new IllegalArgumentException("Falta el recurso de prueba " + name);
        }
        return in;
    }
}
