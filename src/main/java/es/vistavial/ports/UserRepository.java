/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.ports;

import es.vistavial.domain.Direction;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Persistencia de preferencias, favoritos, alertas y avisos enviados. */
public interface UserRepository {

    /**
     * Preferencias de un usuario.
     *
     * @param accepted el usuario aceptó el aviso de uso
     * @param radiusKm radio de «Cerca de mí», en kilómetros
     * @param cameraCount número de cámaras que se muestran en «Cerca de mí»
     * @param direction sentido preferido al buscar cámaras por carretera y PK
     * @param language idioma de la interfaz ({@code es} o {@code en})
     * @param warnings el usuario recibe avisos de incidencias graves en sus favoritos
     * @param plainText modo de lectura simplificada (sin emojis ni formato)
     */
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

        /** Nombre de la columna de la tabla {@code users} donde se guarda el ajuste. */
        private final String column;

        /**
         * Asocia el ajuste a su columna.
         *
         * @param column nombre de la columna
         */
        Setting(String column) {
            this.column = column;
        }

        /**
         * Columna de la tabla {@code users} donde se guarda el ajuste.
         *
         * @return el nombre de la columna
         */
        public String column() {
            return column;
        }
    }

    /**
     * Favorito: una cámara concreta ({@code camera} no vacío) o un tramo de carretera entre dos PK.
     *
     * @param id identificador
     * @param label nombre que ve el usuario
     * @param camera identificador de la cámara, o cadena vacía si es un tramo
     * @param road clave normalizada de la carretera
     * @param lo PK inicial (en una cámara, su PK; 0 si no tiene)
     * @param hi PK final (en una cámara, su PK; 0 si no tiene)
     * @param group grupo al que pertenece, o 0 si no tiene
     */
    record Favorite(long id, String label, String camera, String road, double lo, double hi, long group) {

        /**
         * Favorito sin grupo.
         *
         * @param id identificador
         * @param label nombre que ve el usuario
         * @param camera identificador de la cámara, o cadena vacía si es un tramo
         * @param road clave normalizada de la carretera
         * @param lo PK inicial
         * @param hi PK final
         */
        public Favorite(long id, String label, String camera, String road, double lo, double hi) {
            this(id, label, camera, road, lo, hi, 0);
        }

        /**
         * {@code true} si el favorito es un tramo y no una cámara concreta.
         *
         * @return {@code true} si es un tramo
         */
        public boolean isSegment() {
            return camera == null || camera.isEmpty();
        }

        /**
         * {@code true} si el favorito pertenece a un grupo.
         *
         * @return {@code true} si tiene grupo
         */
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
     * Cámara que se quiere guardar como favorito.
     *
     * @param label  nombre del favorito
     * @param camera identificador de la cámara
     * @param road   clave de la carretera
     * @param pk     punto kilométrico (0 si no se publica)
     */
    record NewFavorite(String label, String camera, String road, double pk) {
    }

    /**
     * Resultado de guardar varias cámaras en un grupo.
     *
     * @param added cámaras que no eran favoritas y se han guardado
     * @param moved cámaras que ya eran favoritas de otro grupo y se han movido a este
     */
    record GroupSave(int added, int moved) {
    }

    /**
     * Alerta programada «Mi trayecto».
     *
     * @param id identificador
     * @param user usuario al que pertenece
     * @param clock hora local de Madrid en formato {@code HH:mm}
     * @param days  días ISO (1 = lunes … 7 = domingo) concatenados, p. ej. {@code "12345"}
     * @param favorites identificadores de los favoritos que se muestran, en orden
     */
    record Alarm(long id, long user, String clock, String days, List<Long> favorites) {
    }

    /**
     * Entrega de una alerta que está pendiente (aún no confirmada por Telegram).
     *
     * @param user    destinatario
     * @param key     clave de envío ({@code alarm:<id>:<fecha>})
     * @param alarm   identificador de la alerta
     * @param created momento en que se programó la entrega (segundos Unix)
     */
    record PendingAlarm(long user, String key, long alarm, long created) {
    }

    /**
     * Preferencias del usuario; si es nuevo, se crea con los valores por defecto.
     *
     * @param user identificador de Telegram del usuario
     * @return sus preferencias
     */
    Preferences preferences(long user);

    /**
     * Cambia un ajuste del usuario.
     *
     * @param user identificador de Telegram del usuario
     * @param setting ajuste que se cambia
     * @param value valor nuevo (booleano, número o texto, según el ajuste)
     */
    void update(long user, Setting setting, Object value);

    /**
     * Favoritos del usuario, en el orden en que los guardó.
     *
     * @param user identificador de Telegram del usuario
     * @return sus favoritos
     */
    List<Favorite> favorites(long user);

    /**
     * Un favorito del usuario, si existe y es suyo.
     *
     * @param user identificador de Telegram del usuario
     * @param id identificador del favorito
     * @return el favorito, o vacío si no existe o es de otro usuario
     */
    Optional<Favorite> favorite(long user, long id);

    /**
     * Guarda un favorito y devuelve su identificador (el existente si ya estaba guardado).
     *
     * @param user identificador de Telegram del usuario
     * @param label nombre que ve el usuario
     * @param camera identificador de la cámara, o cadena vacía si es un tramo
     * @param road clave normalizada de la carretera
     * @param lo PK inicial
     * @param hi PK final
     * @return el identificador del favorito
     */
    long addFavorite(long user, String label, String camera, String road, double lo, double hi);

    /**
     * Cambia el nombre de un favorito del usuario.
     *
     * @param user identificador de Telegram del usuario
     * @param id identificador del favorito
     * @param label nombre nuevo
     */
    void renameFavorite(long user, long id, String label);

    /**
     * Elimina un favorito y lo quita de las alertas que lo incluían (las que se quedan vacías se eliminan).
     *
     * @param user identificador de Telegram del usuario
     * @param id identificador del favorito
     */
    void removeFavorite(long user, long id);

    /**
     * Grupos del usuario que tienen algún favorito, por orden alfabético.
     *
     * @param user identificador de Telegram del usuario
     * @return sus grupos
     */
    List<Group> groups(long user);

    /**
     * Un grupo del usuario, si existe y es suyo.
     *
     * @param user identificador de Telegram del usuario
     * @param id identificador del grupo
     * @return el grupo, o vacío si no existe o es de otro usuario
     */
    Optional<Group> group(long user, long id);

    /**
     * Crea un grupo, o devuelve el existente con un nombre equivalente (sin distinguir mayúsculas ni tildes:
     * «Área» y «AREA» son el mismo grupo), y devuelve su identificador.
     *
     * @param user identificador de Telegram del usuario
     * @param name nombre del grupo
     * @return el identificador del grupo
     */
    long addGroup(long user, String name);

    /**
     * Cambia el nombre de un grupo. Si el usuario ya tenía otro grupo con ese nombre, ambos se unen.
     *
     * @param user identificador de Telegram del usuario
     * @param id identificador del grupo
     * @param name nombre nuevo
     * @return el identificador del grupo resultante
     */
    long renameGroup(long user, long id, String name);

    /**
     * Deshace un grupo: sus favoritos se conservan, sin grupo.
     *
     * @param user identificador de Telegram del usuario
     * @param id identificador del grupo
     */
    void removeGroup(long user, long id);

    /**
     * Elimina un grupo del usuario junto con todos sus favoritos, que también se quitan de las alertas (las
     * que se quedan vacías se eliminan).
     * Si el grupo no es del usuario, no se cambia nada.
     *
     * @param user identificador de Telegram del usuario
     * @param id identificador del grupo
     * @return número de favoritos eliminados
     */
    int deleteGroup(long user, long id);

    /**
     * Mueve un favorito del usuario a uno de sus grupos, o lo deja sin grupo con {@code group = 0}.
     * Los grupos vacíos se eliminan.
     *
     * @param user identificador de Telegram del usuario
     * @param favorite identificador del favorito
     * @param group identificador del grupo, o 0 para dejarlo sin grupo
     * @return {@code false} si el favorito o el grupo no son del usuario (no se cambia nada)
     */
    boolean setFavoriteGroup(long user, long favorite, long group);

    /**
     * Guarda varias cámaras en un grupo del usuario en una sola operación: las que no eran favoritas se
     * añaden y las que lo eran se mueven al grupo.
     * Si el grupo no es del usuario, no se cambia nada.
     *
     * @param user identificador de Telegram del usuario
     * @param cameras cámaras que se guardan
     * @param group identificador del grupo
     * @return cuántas se añadieron y cuántas se movieron
     */
    GroupSave saveToGroup(long user, List<NewFavorite> cameras, long group);

    /**
     * Crea una alerta programada con los favoritos indicados.
     *
     * @param user identificador de Telegram del usuario
     * @param clock hora local de Madrid en formato {@code HH:mm}
     * @param days días ISO concatenados (1 = lunes … 7 = domingo), p. ej. {@code "12345"}
     * @param favorites identificadores de los favoritos que se muestran, en orden
     */
    void addAlarm(long user, String clock, String days, List<Long> favorites);

    /**
     * Alertas de todos los usuarios que no han bloqueado el bot, ordenadas por hora.
     *
     * @return las alertas
     */
    List<Alarm> alarms();

    /**
     * Alertas del usuario, ordenadas por hora.
     *
     * @param user identificador de Telegram del usuario
     * @return sus alertas
     */
    List<Alarm> alarms(long user);

    /**
     * Elimina una alerta del usuario.
     *
     * @param user identificador de Telegram del usuario
     * @param id identificador de la alerta
     */
    void removeAlarm(long user, long id);

    /**
     * Registra entregas de alertas pendientes y guarda a la vez el dato interno {@code stateKey} (el último
     * minuto revisado), en una sola transacción: si el bot se detiene justo después, al volver a arrancar las
     * entregas siguen pendientes y se envían.
     *
     * @param due entregas que pasan a estar pendientes
     * @param stateKey clave del dato interno que se guarda con ellas
     * @param stateValue valor del dato interno
     */
    void addPendingAlarms(List<PendingAlarm> due, String stateKey, String stateValue);

    /**
     * Entregas de alertas pendientes, de la más antigua a la más reciente.
     *
     * @return las entregas pendientes
     */
    List<PendingAlarm> pendingAlarms();

    /**
     * Da por terminada una entrega pendiente (enviada, cancelada o abandonada tras varios intentos).
     *
     * @param user identificador de Telegram del usuario
     * @param key clave de la entrega
     */
    void removePendingAlarm(long user, String key);

    /**
     * Indica si ya se envió el aviso identificado por {@code key}.
     *
     * @param user identificador de Telegram del usuario
     * @param key clave del aviso (p. ej. {@code alarm:12:2026-12-04} o {@code event:<id>:<nivel>})
     * @return {@code true} si ya consta como enviado
     */
    boolean wasSent(long user, String key);

    /**
     * Avisos ya enviados al usuario cuya clave empieza por {@code prefix}, en una sola consulta (para no
     * preguntar uno por uno con {@link #wasSent}).
     *
     * @param user identificador de Telegram del usuario
     * @param prefix principio común de las claves (p. ej. {@code event:})
     * @return las claves encontradas
     */
    Set<String> sentKeys(long user, String prefix);

    /**
     * Registra que se envió el aviso {@code key} al usuario.
     *
     * @param user identificador de Telegram del usuario
     * @param key clave del aviso
     */
    void markSent(long user, String key);

    /**
     * Usuarios que aceptaron el aviso de uso, activaron los avisos de incidencias graves y no bloquearon el
     * bot.
     *
     * @return los identificadores de los usuarios suscritos
     */
    List<Long> warningSubscribers();

    /**
     * Favoritos de todos los usuarios de {@link #warningSubscribers()}, en una sola consulta; los suscritos
     * sin favoritos no aparecen.
     *
     * @return los favoritos de cada usuario suscrito, por identificador de usuario
     */
    Map<Long, List<Favorite>> warningFavorites();

    /**
     * Marca si el usuario bloqueó el bot.
     * Mientras está bloqueado no se le envían alertas ni avisos, pero se conservan para cuando vuelva a
     * escribir.
     *
     * @param user identificador de Telegram del usuario
     * @param blocked {@code true} si ha bloqueado el bot
     */
    void setBlocked(long user, boolean blocked);

    /**
     * Indica si el usuario bloqueó el bot (véase {@link #setBlocked}).
     *
     * @param user identificador de Telegram del usuario
     * @return {@code true} si lo ha bloqueado
     */
    boolean isBlocked(long user);

    /**
     * Valor guardado de un dato interno del bot (p. ej. el último minuto revisado por las alertas).
     *
     * @param key nombre del dato
     * @return su valor, o vacío si no se ha guardado
     */
    Optional<String> state(String key);

    /**
     * Guarda un dato interno del bot.
     *
     * @param key nombre del dato
     * @param value valor
     */
    void saveState(String key, String value);

    /** Elimina los registros de avisos enviados que ya no hacen falta para evitar repeticiones. */
    void purgeSent();

    /**
     * Contabiliza una consulta del usuario.
     *
     * @param user identificador de Telegram del usuario
     */
    void recordVisit(long user);

    /**
     * Totales para el comando de administración: usuarios, consultas, favoritos y alertas.
     *
     * @return {usuarios, consultas, favoritos, alertas}
     */
    long[] totals();
}
