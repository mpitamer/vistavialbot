/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
/**
 * Fuentes de datos de tráfico: descarga e interpretación de las publicaciones DATEX II 3.7 de la DGT y de las
 * de Cataluña y el País Vasco, donde la DGT no gestiona el tráfico: cámaras del Servei Català de Trànsit y de
 * Open Data Euskadi ({@link es.vistavial.adapters.dgt.RegionalParsers}) e incidencias de sus organismos
 * ({@link es.vistavial.adapters.dgt.LiveIncidents}) o, de respaldo, de la copia de la DGT en DATEX II 1.0
 * ({@link es.vistavial.adapters.dgt.RegionalIncidents}).
 *
 * <p>Los documentos se leen en streaming (StAX) con las entidades externas desactivadas.
 *
 * <p>{@link es.vistavial.adapters.dgt.TrafficFeeds} implementa {@link es.vistavial.ports.TrafficSource}:
 * programa la descarga de cada fuente, combina las incidencias de la DGT con las autonómicas (sin duplicar
 * las que publican ambas) y publica cada parte completo de una vez, de modo que los lectores nunca ven datos
 * a medio actualizar.
 */
package es.vistavial.adapters.dgt;
