/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.ports;

import es.vistavial.domain.Direction;
import java.util.List;
import java.util.Optional;

/** Persistencia de preferencias, favoritos, alertas y avisos enviados. */
public interface UserRepository {

    /** Preferencias de un usuario. */
    record Preferences(boolean accepted, int radiusKm, int cameraCount, Direction direction, String language,
            boolean warnings, boolean plainText) {
    }

    /** Ajustes que pueden modificarse con {@link #update(long, Setting, Object)}. */
    enum Setting {
        /** El usuario aceptó el aviso de uso responsable. */
        ACCEPTED("accepted"),
        /** Radio de búsqueda de incidencias y paneles, en km. */
        RADIUS("radius"),
        /** Número de cámaras cercanas que se muestran. */
        COUNT("count"),
        /** Sentido preferido en las búsquedas. */
        DIRECTION("direction"),
        /** Idioma de la interfaz. */
        LANGUAGE("language"),
        /** Avisos automáticos de cortes y accidentes en los favoritos. */
        WARNINGS("warnings"),
        /** Lectura simplificada (sin emojis). */
        PLAIN_TEXT("plain");

        private final String column;

        /** Asocia el ajuste a su columna. */
        Setting(String column) {
            this.column = column;
        }

        /** Columna de la tabla {@code users} donde se guarda el ajuste. */
        public String column() {
            return column;
        }
    }

    /**
     * Favorito: una cámara concreta ({@code camera} no vacío) o un tramo de carretera entre dos PK.
     */
    record Favorite(long id, String label, String camera, String road, double lo, double hi) {
        /** {@code true} si el favorito es un tramo y no una cámara concreta. */
        public boolean isSegment() {
            return camera == null || camera.isEmpty();
        }
    }

    /**
     * Alerta programada «Mi trayecto».
     *
     * @param clock hora local de Madrid en formato {@code HH:mm}
     * @param days  días ISO (1 = lunes … 7 = domingo) concatenados, p. ej. {@code "12345"}
     */
    record Alarm(long id, long user, String clock, String days, List<Long> favorites) {
    }

    /** Preferencias del usuario; si es nuevo, se crea con los valores por defecto. */
    Preferences preferences(long user);

    /** Cambia un ajuste del usuario. */
    void update(long user, Setting setting, Object value);

    /** Favoritos del usuario, en el orden en que los guardó. */
    List<Favorite> favorites(long user);

    /** Un favorito del usuario, si existe y es suyo. */
    Optional<Favorite> favorite(long user, long id);

    /** Guarda un favorito y devuelve su identificador (el existente si ya estaba guardado). */
    long addFavorite(long user, String label, String camera, String road, double lo, double hi);

    /** Cambia el nombre de un favorito del usuario. */
    void renameFavorite(long user, long id, String label);

    /** Elimina un favorito y lo quita de las alertas que lo incluían (las que se quedan vacías se eliminan). */
    void removeFavorite(long user, long id);

    /** Crea una alerta programada con los favoritos indicados. */
    void addAlarm(long user, String clock, String days, List<Long> favorites);

    /** Todas las alertas de todos los usuarios, ordenadas por hora. */
    List<Alarm> alarms();

    /** Alertas del usuario, ordenadas por hora. */
    List<Alarm> alarms(long user);

    /** Elimina una alerta del usuario. */
    void removeAlarm(long user, long id);

    /** Indica si ya se envió el aviso identificado por {@code key}. */
    boolean wasSent(long user, String key);

    /** Registra que se envió el aviso {@code key} al usuario. */
    void markSent(long user, String key);

    /** Usuarios que aceptaron el aviso de uso y activaron los avisos de incidencias graves. */
    List<Long> warningSubscribers();

    /** Contabiliza una consulta del usuario. */
    void recordVisit(long user);

    /** Totales para el comando de administración: usuarios, consultas, favoritos y alertas. */
    long[] totals();
}
