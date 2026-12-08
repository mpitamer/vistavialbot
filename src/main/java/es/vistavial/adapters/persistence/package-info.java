/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
/**
 * Persistencia de usuarios, favoritos, alertas y avisos enviados en SQLite, con copias de seguridad diarias.
 *
 * <p>{@link es.vistavial.adapters.persistence.SqliteUserRepository} implementa
 * {@link es.vistavial.ports.UserRepository} y migra el esquema al arrancar ({@code pragma user_version});
 * {@link es.vistavial.adapters.persistence.DatabaseBackups} hace y valida las copias diarias.
 */
package es.vistavial.adapters.persistence;
