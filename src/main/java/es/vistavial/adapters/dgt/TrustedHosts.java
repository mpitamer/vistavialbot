/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.dgt;

import java.net.URI;
import java.util.List;
import java.util.Locale;

/**
 * Servidores de los que el bot acepta imágenes de cámaras y redirecciones.
 *
 * <p>Las direcciones de las cámaras vienen en datos externos: si alguien los manipulara, podría hacer que el
 * bot
 * pidiera direcciones de la red local (el router, el propio equipo) o mostrara imágenes de cualquier sitio.
 */
final class TrustedHosts {

    /** Dominios admitidos, con todos sus subdominios. */
    private static final List<String> DOMAINS = List.of("dgt.es", "gencat.cat", "mobilitat.ad", "terrassa.cat",
            "euskadi.eus", "trafikoa.eus", "trafikoa.net", "bizkaimove.com", "bilbao.eus", "donostia.eus",
            "vitoria-gasteiz.org");

    /** Solo métodos estáticos. */
    private TrustedHosts() {
    }

    /**
     * Indica si una dirección es de un servidor admitido: {@code http} o {@code https}, en su puerto
     * habitual.
     *
     * @param url dirección
     * @return {@code true} si se admite; {@code false} también si no es una dirección válida
     */
    static boolean allows(String url) {
        try {
            return allows(URI.create(url.strip()));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Como {@link #allows(String)}, con la dirección ya interpretada.
     *
     * @param uri dirección
     * @return {@code true} si se admite
     */
    static boolean allows(URI uri) {
        boolean usualPort = switch (String.valueOf(uri.getScheme()).toLowerCase(Locale.ROOT)) {
            case "https" -> uri.getPort() == -1 || uri.getPort() == 443;
            case "http" -> uri.getPort() == -1 || uri.getPort() == 80;
            default -> false;
        };
        // Con un punto delante valen el dominio y sus subdominios, pero no «falsadgt.es».
        String host = "." + String.valueOf(uri.getHost()).toLowerCase(Locale.ROOT);
        return usualPort && DOMAINS.stream().anyMatch(d -> host.endsWith("." + d));
    }
}
