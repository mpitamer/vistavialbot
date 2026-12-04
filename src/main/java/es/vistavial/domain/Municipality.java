/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.domain;

/**
 * Municipio de España.
 *
 * @param code       código del INE (cinco cifras: provincia y municipio)
 * @param name       nombre oficial («Donostia/San Sebastián», «A Coruña»)
 * @param province   provincia
 * @param point      centro del municipio
 * @param population habitantes (aproximados), para ordenar los municipios del mismo nombre
 */
public record Municipality(String code, String name, String province, GeoPoint point, int population) {

    /**
     * Nombre con la provincia entre paréntesis, salvo que se llamen igual («Getafe (Madrid)», «Madrid»).
     *
     * @return el nombre para mostrar
     */
    public String label() {
        return Roads.fold(name).equals(Roads.fold(province)) ? name : name + " (" + province + ")";
    }
}
