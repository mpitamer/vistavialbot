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
    record Favorite(long id, String label, String camera, String road, double lo, double hi, long group) {

        /** Favorito sin grupo. */
        public Favorite(long id, String label, String camera, String road, double lo, double hi) {
            this(id, label, camera, road, lo, hi, 0);
        }

        /** {@code true} si el favorito es un tramo y no una cámara concreta. */
        public boolean isSegment() {
            return camera == null || camera.isEmpty();
        }

        /** {@code true} si el favorito pertenece a un grupo. */
        public boolean grouped() {
            return group != 0;
        }
    }

    /**
     * Grupo de favoritos («Casa», «Trabajo»…), para consultar de una vez las cámaras de un lugar.
     *
     * @param id        identificador
     * @param name      nombre elegido por el usuario
     * @param favorites número de favoritos del grupo
     */
    record Group(long id, String name, int favorites) {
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
    /** Grupos del usuario que tienen algún favorito, por orden alfabético. */
    List<Group> groups(long user);

    /** Un grupo del usuario, si existe y es suyo. */
    Optional<Group> group(long user, long id);

    /** Crea un grupo (o devuelve el existente con ese nombre, sin distinguir mayúsculas) y devuelve su identificador. */
    long addGroup(long user, String name);

    /**
     * Cambia el nombre de un grupo. Si el usuario ya tenía otro grupo con ese nombre, ambos se unen.
     *
     * @return el identificador del grupo resultante
     */
    long renameGroup(long user, long id, String name);

    /** Deshace un grupo: sus favoritos se conservan, sin grupo. */
    void removeGroup(long user, long id);

    /** Mueve un favorito a un grupo, o lo deja sin grupo con {@code group = 0}. Los grupos vacíos se eliminan. */
    void setFavoriteGroup(long user, long favorite, long group);

    void addAlarm(long user, String clock, String days, List<Long> favorites);

    /** Alertas de todos los usuarios que no han bloqueado el bot, ordenadas por hora. */
    List<Alarm> alarms();

    /** Alertas del usuario, ordenadas por hora. */
    List<Alarm> alarms(long user);

    /** Elimina una alerta del usuario. */
    void removeAlarm(long user, long id);

    /** Indica si ya se envió el aviso identificado por {@code key}. */
    boolean wasSent(long user, String key);

    /** Registra que se envió el aviso {@code key} al usuario. */
    void markSent(long user, String key);

    /** Usuarios que aceptaron el aviso de uso, activaron los avisos de incidencias graves y no bloquearon el bot. */
    List<Long> warningSubscribers();

    /**
     * Marca si el usuario bloqueó el bot. Mientras está bloqueado no se le envían alertas ni avisos, pero se conservan
     * para cuando vuelva a escribir.
     */
    void setBlocked(long user, boolean blocked);

    /** Valor guardado de un dato interno del bot (p. ej. el último minuto revisado por las alertas). */
    Optional<String> state(String key);

    /** Guarda un dato interno del bot. */
    void saveState(String key, String value);

    /** Elimina los registros de avisos enviados que ya no hacen falta para evitar repeticiones. */
    void purgeSent();

    /** Contabiliza una consulta del usuario. */
    void recordVisit(long user);

    /** Totales para el comando de administración: usuarios, consultas, favoritos y alertas. */
    long[] totals();
}
