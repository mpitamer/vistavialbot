/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Un «carril» por usuario: sus tareas se ejecutan de una en una y en orden, y las de usuarios distintos, en
 * paralelo y sin un número fijo de carriles.
 * Así, alguien que espera una descarga lenta o el turno de envío a Telegram no retrasa a nadie más.
 * Cada carril es un hilo virtual que solo existe mientras su usuario tiene tareas pendientes.
 */
final class UserLanes implements AutoCloseable {

    /** Registro de la clase. */
    private static final Logger log = LoggerFactory.getLogger(UserLanes.class);

    /** Tareas pendientes de un usuario y si ya hay un hilo ejecutándolas. */
    private static final class Lane {
        /** Tareas en espera, en orden de llegada. */
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        /** {@code true} mientras un hilo está vaciando el carril. */
        boolean running;

        /** Crea un carril vacío y parado. */
        Lane() {
        }
    }

    /** Hilos virtuales de los carriles, uno por carril activo. */
    private final ExecutorService threads = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("lane-", 0)
            .factory());
    /** Carriles activos por usuario; un carril se elimina al quedarse vacío. */
    private final ConcurrentHashMap<Long, Lane> lanes = new ConcurrentHashMap<>();

    /** Crea el conjunto de carriles, sin ninguno activo. */
    UserLanes() {
    }

    /**
     * Encola una tarea en el carril del usuario: se ejecuta después de las que ya tenía.
     *
     * @param user identificador de Telegram del usuario
     * @param task tarea
     * @return {@code false} si se ha descartado porque el bot se está deteniendo
     */
    boolean submit(long user, Runnable task) {
        try {
            lanes.compute(user, (key, lane) -> {
                Lane l = lane == null ? new Lane() : lane;
                if (!l.running) {
                    threads.execute(() -> drain(user)); // Antes de cambiar nada: si se rechaza, el carril no cambia.
                    l.running = true;
                }
                l.tasks.add(task);
                return l;
            });
            return true;
        } catch (RejectedExecutionException e) {
            log.debug("Tarea descartada: el bot se está deteniendo.");
            return false;
        }
    }

    /**
     * Ejecuta las tareas del usuario hasta vaciar su carril, que entonces se elimina.
     *
     * @param user identificador de Telegram del usuario
     */
    private void drain(long user) {
        while (true) {
            var next = new Runnable[1];
            lanes.computeIfPresent(user, (key, lane) -> {
                next[0] = lane.tasks.poll();
                if (next[0] == null) {
                    lane.running = false;
                    return null; // Carril vacío: se libera.
                }
                return lane;
            });
            if (next[0] == null) {
                return;
            }
            try {
                next[0].run();
            } catch (RuntimeException | StackOverflowError e) {
                log.warn("Error inesperado al atender a un usuario: {}", e.toString());
            } catch (Error e) {
                // Sin esto el carril se quedaría «en marcha» sin hilo que lo atienda y el usuario no volvería
                // a recibir respuesta: se libera para que la próxima tarea lo reanude.
                lanes.computeIfPresent(user, (key, lane) -> {
                    lane.running = false;
                    return lane.tasks.isEmpty() ? null : lane;
                });
                throw e;
            }
        }
    }

    /**
     * Usuarios con tareas en curso o pendientes.
     *
     * @return el número de usuarios
     */
    int active() {
        return lanes.size();
    }

    /**
     * Deja de aceptar tareas y espera a que terminen las que están en curso, como mucho {@code wait}.
     *
     * @param wait espera máxima
     * @return {@code true} si terminaron todas a tiempo
     * @throws InterruptedException si se interrumpe la espera
     */
    boolean shutdown(Duration wait) throws InterruptedException {
        threads.shutdown();
        return threads.awaitTermination(wait.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        threads.shutdownNow();
    }
}
