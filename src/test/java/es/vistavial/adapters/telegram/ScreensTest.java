/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;

/** Reparto de los botones entre los grupos de pantallas. */
class ScreensTest {

    /**
     * Cada prefijo de botón pertenece a un solo grupo, y ninguno a «pax», que atiende {@link BotController}:
     * así el orden en que se pregunta a los grupos no cambia qué pantalla responde.
     */
    @Test
    void everyButtonPrefixBelongsToOneGroup() {
        var screens = new Screens(null, null, null, null, null, null, new ConcurrentHashMap<>());
        var seen = new HashSet<>(Set.of("pax"));
        for (ScreenGroup group : screens.groups) {
            for (String prefix : group.prefixes()) {
                assertTrue(seen.add(prefix), "Prefijo repetido: " + prefix);
            }
        }
        assertTrue(seen.containsAll(Set.of("menu", "cam", "fav+", "fgxy", "plain", "acs", "isearch", "rres", "adel")),
                "Están los botones de todos los grupos");
    }
}
