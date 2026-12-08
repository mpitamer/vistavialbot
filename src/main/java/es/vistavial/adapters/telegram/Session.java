/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import es.vistavial.application.Corridor;
import es.vistavial.domain.Camera;
import es.vistavial.domain.GeoPoint;
import java.util.List;

/** Estado efímero de la conversación de un usuario (no se persiste). */
final class Session {
    /**
     * Pregunta pendiente que espera un texto: {@code pk}, {@code rename}, {@code group-new},
     * {@code group-rename}, {@code alarm-time}, {@code incident-search}, {@code route-origin},
     * {@code route-destination} o {@code accidents} (ubicación para los accidentes cercanos); vacía si no hay
     * ninguna.
     */
    String prompt = "";
    /** Argumento de la pregunta pendiente (la carretera del PK, el favorito o el grupo que se renombra). */
    String promptArg = "";
    /** Última ubicación consultada en «Cerca de mí». */
    GeoPoint location;
    /** Municipio de {@link #location} si se buscó por su nombre («Getafe (Madrid)»); {@code null} si no. */
    String locationName;
    /** Origen de la ruta en preparación. */
    GeoPoint routeOrigin;
    /** Cámaras de la última lista mostrada, para el botón de álbum. */
    List<Camera> album = List.of();
    /** Favoritos elegidos para la alerta en preparación. */
    List<Long> alarmFavorites = List.of();
    /** Días elegidos para la alerta en preparación (1 = lunes … 7 = domingo). */
    String alarmDays = "";
    /** Acción que se repite cuando el usuario confirma que viaja como acompañante. */
    String pending = "";
    /**
     * Versión de {@link #album}: los botones de álbum la llevan, y uno de un mensaje anterior a la lista
     * actual se reconoce como caducado en lugar de enviar las cámaras de otra lista.
     */
    int albumSeq;
    /** Destino del botón «Atrás» tras un álbum y en la petición de confirmar el modo acompañante. */
    String albumBack = "menu";
    /** Destino de «Atrás» en las listas de incidencias y paneles cercanos. */
    String nearBack = "near";
    /** Destino de «Atrás» mientras se pide una ubicación (teclado de respuesta). */
    String locationBack = "menu";
    /** Última ruta calculada, para volver a ella tras un álbum. */
    Corridor lastRoute;
    /** Cámaras de la última búsqueda «Cerca de mí», entre las que se eligen las que se guardan en un grupo. */
    List<Camera> nearCameras = List.of();
    /**
     * Versión de {@link #nearCameras}: los botones la llevan y, si se hizo otra búsqueda después, un botón de
     * un mensaje anterior se reconoce como caducado en lugar de actuar sobre la lista nueva.
     */
    int nearSeq;
    /** Identificadores de las cámaras marcadas para guardarlas en un grupo. */
    List<String> groupCameras = List.of();
    /** Favorito que se va a mover de grupo (0 si se están guardando cámaras cercanas). */
    long groupFavorite;
    /**
     * Destino de «Atrás» al elegir el grupo cuando se guarda la cámara que se estaba viendo ({@code cam:ID});
     * vacío en los demás casos.
     */
    String groupBack = "";
    /**
     * Lista de accidentes, con su página, a la que vuelve «Atrás» desde la foto, la ficha o el álbum de un
     * accidente ({@code ace:0}, {@code acn:1}…); la elección de zona si aún no se ha abierto ninguna.
     */
    String accidentBack = "acc";
    /** Última actividad (segundos Unix), para liberar las sesiones inactivas. */
    volatile long seen;

    /** Crea una sesión sin preguntas pendientes ni listas mostradas. */
    Session() {
    }
}
