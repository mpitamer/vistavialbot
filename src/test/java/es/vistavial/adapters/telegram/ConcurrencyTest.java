/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Carriles por usuario y reparto de los envíos a Telegram. */
class ConcurrencyTest {

    /** Las tareas de un usuario van en orden; las de otro no esperan a que terminen. */
    @Test
    void runsEachUserInOrderWithoutBlockingOthers() throws Exception {
        try (var lanes = new UserLanes()) {
            var order = new CopyOnWriteArrayList<Integer>();
            var release = new CountDownLatch(1);
            var otherDone = new CountDownLatch(1);
            lanes.submit(1, () -> {
                try {
                    release.await(); // Una descarga muy lenta del usuario 1.
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                order.add(1);
            });
            for (int n = 2; n <= 5; n++) {
                int task = n;
                lanes.submit(1, () -> order.add(task));
            }
            lanes.submit(2, otherDone::countDown);
            assertTrue(otherDone.await(2, TimeUnit.SECONDS), "El usuario 2 no espera al usuario 1");
            release.countDown();
            assertTrue(lanes.shutdown(Duration.ofSeconds(2)));
            assertEquals(List.of(1, 2, 3, 4, 5), order, "En el orden en que llegaron");
            assertEquals(0, lanes.active(), "Los carriles vacíos se liberan");
        }
    }

    /**
     * Con el cubo vacío y un envío en segundo plano esperando, la respuesta a un usuario sale antes: el segundo plano
     * solo usa el ritmo que sobra.
     */
    @Test
    void answersUsersBeforeBackgroundSends() throws Exception {
        var limiter = new SendLimiter(10, 1);
        var order = new CopyOnWriteArrayList<String>();
        Map<String, Object> message = Map.of("text", "x");
        limiter.acquire("sendMessage", message); // Vacía el cubo.
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var backgroundStarted = new CountDownLatch(1);
            threads.submit(() -> {
                SendLimiter.background(() -> {
                    backgroundStarted.countDown();
                    for (int n = 0; n < 3; n++) {
                        limiter.acquire("sendPhoto", message);
                        order.add("alerta");
                    }
                });
                return null;
            });
            backgroundStarted.await();
            Thread.sleep(20);
            threads.submit(() -> {
                limiter.acquire("sendMessage", message);
                order.add("respuesta");
                return null;
            });
        }
        assertEquals("respuesta", order.getFirst(), "La respuesta adelanta a las alertas: " + order);
        assertEquals(4, order.size());
    }

    /** Sin nadie más usando el bot, los envíos en segundo plano salen a todo el ritmo permitido. */
    @Test
    void sendsInBackgroundAtFullRateWhenIdle() throws Exception {
        var limiter = new SendLimiter(50, 1);
        Map<String, Object> message = Map.of("text", "x");
        long start = System.nanoTime();
        SendLimiter.background(() -> {
            for (int n = 0; n < 11; n++) {
                limiter.acquire("sendMessage", message);
            }
        });
        long millis = (System.nanoTime() - start) / 1_000_000;
        assertTrue(millis >= 180 && millis < 600, "10 envíos a 50 por segundo: unos 200 ms, no " + millis);
        assertEquals(0, limiter.acquire("getUpdates", Map.of()), "Las consultas no cuentan para el límite");
    }
}
