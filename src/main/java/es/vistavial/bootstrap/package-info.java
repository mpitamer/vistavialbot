/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
/**
 * Arranque de la aplicación: lectura de la configuración y conexión de todos los componentes.
 *
 * <p>Es el único paquete que conoce todos los adaptadores: {@link es.vistavial.bootstrap.Main} los crea, los conecta a
 * mano (sin contenedor de inyección de dependencias) y los cierra en orden inverso al parar.
 */
package es.vistavial.bootstrap;
