/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Pruebas de los carriles por usuario: orden de las tareas y recuperación tras un fallo. */
class UserLanesTest {

    /** Las tareas de un usuario se ejecutan en orden, y un fallo en una no impide las siguientes. */
    @Test
    void keepsServingTheUserAfterAFailingTask() throws Exception {
        var done = new CopyOnWriteArrayList<String>();
        try (var lanes = new UserLanes()) {
            var first = new CountDownLatch(1);
            lanes.submit(1, () -> done.add("a"));
            lanes.submit(1, () -> {
                throw new IllegalStateException("fallo de una pantalla");
            });
            lanes.submit(1, () -> {
                done.add("b");
                first.countDown();
            });
            assertTrue(first.await(5, TimeUnit.SECONDS));

            // Un Error termina el hilo del carril, pero el carril se libera: la tarea siguiente vuelve a
            // atenderse.
            var second = new CountDownLatch(1);
            lanes.submit(1, () -> {
                throw new AssertionError("error grave");
            });
            awaitIdle(lanes);
            lanes.submit(1, () -> {
                done.add("c");
                second.countDown();
            });
            assertTrue(second.await(5, TimeUnit.SECONDS), "El usuario no se queda sin respuesta");
            assertEquals(List.of("a", "b", "c"), done);
            assertTrue(lanes.shutdown(Duration.ofSeconds(5)));
        }
    }

    /**
     * Espera a que el carril que falló deje de estar en marcha (ya no tiene tareas ni hilo).
     *
     * @param lanes carriles
     * @throws InterruptedException si se interrumpe la espera
     */
    private static void awaitIdle(UserLanes lanes) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (lanes.active() > 0 && System.nanoTime() < end) {
            Thread.sleep(5);
        }
    }
}
