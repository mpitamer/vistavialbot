/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.dgt;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;

/**
 * Confianza TLS de las descargas: las autoridades de certificación de Java y, además, las raíces incluidas en
 * el programa ({@link #ROOTS}).
 *
 * <p>Los servidores del Gobierno Vasco (cámaras e imágenes de Euskadi) usan certificados de <b>Izenpe</b>, la
 * autoridad de certificación de las administraciones vascas.
 * Windows, macOS y los navegadores confían en ella, pero no está en el almacén de Java, así que sin esto la
 * conexión falla («PKIX path building failed»).
 * Solo se <i>añade</i> esa raíz: todo lo que Java ya considera válido sigue siéndolo, y la comprobación del
 * nombre del servidor y de la cadena de certificados es la de siempre.
 */
final class ExtraTrust {

    /**
     * Raíces añadidas, como recursos PEM.
     * {@code izenpe.pem}: Izenpe.com, SHA-256
     * {@code 25:30:CC:8E:98:32:15:02:BA:D9:6F:9B:1F:BA:1B:09:9E:2D:29:9E:0F:45:48:BB:91:4F:36:3B:C0:D4:53:1F},
     * exportada del almacén de raíces de confianza de Windows.
     */
    static final List<String> ROOTS = List.of("/certs/izenpe.pem");

    /** Clase de utilidades: no se instancia. */
    private ExtraTrust() {
    }

    /**
     * Contexto TLS que confía en las autoridades de Java y en las raíces añadidas.
     *
     * @return el contexto TLS
     */
    static SSLContext context() {
        try {
            var context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[] {trustManager()}, null);
            return context;
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException("No se pudo preparar la confianza TLS", e);
        }
    }

    /**
     * Gestor de confianza combinado: acepta una cadena si la acepta Java o si termina en una raíz añadida.
     *
     * @return el gestor combinado
     * @throws GeneralSecurityException si no se puede crear el almacén de confianza
     * @throws IOException si no se puede leer un certificado añadido
     */
    static X509ExtendedTrustManager trustManager() throws GeneralSecurityException, IOException {
        var defaults = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        defaults.init((KeyStore) null);
        var store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null, null);
        for (String root : ROOTS) {
            store.setCertificateEntry(root, certificate(root));
        }
        var extra = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        extra.init(store);
        return new Combined(extended(defaults), extended(extra));
    }

    /**
     * Lee un certificado PEM de los recursos (se ignoran los comentarios anteriores a {@code -----BEGIN}).
     *
     * @param resource ruta del recurso en el JAR
     * @return el certificado
     * @throws GeneralSecurityException si el contenido no es un certificado X.509
     * @throws IOException si el recurso falta o no se puede leer
     */
    static X509Certificate certificate(String resource) throws GeneralSecurityException, IOException {
        try (InputStream in = ExtraTrust.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("Falta el certificado " + resource);
            }
            String pem = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            int begin = pem.indexOf("-----BEGIN CERTIFICATE-----");
            if (begin < 0) {
                throw new CertificateException("El recurso " + resource + " no es un certificado PEM");
            }
            byte[] bytes = pem.substring(begin).getBytes(StandardCharsets.US_ASCII);
            return (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(bytes));
        }
    }

    /**
     * El gestor de confianza X.509 extendido de una fábrica (el de PKIX siempre lo es).
     *
     * @param factory fábrica ya inicializada
     * @return el gestor
     */
    private static X509ExtendedTrustManager extended(TrustManagerFactory factory) {
        return Arrays.stream(factory.getTrustManagers()).filter(X509ExtendedTrustManager.class::isInstance)
                .map(X509ExtendedTrustManager.class::cast).findFirst()
                .orElseThrow(() -> new IllegalStateException("Sin gestor de confianza X.509"));
    }

    /**
     * Prueba primero el gestor de Java y, si rechaza la cadena, el de las raíces añadidas.
     * Ambos comprueban la cadena completa y el nombre del servidor; si los dos la rechazan, se informa del
     * error de Java.
     */
    private static final class Combined extends X509ExtendedTrustManager {
        /** Gestor con las autoridades de Java. */
        private final X509ExtendedTrustManager system;
        /** Gestor con las raíces añadidas. */
        private final X509ExtendedTrustManager added;

        /**
         * Combina el gestor de Java con el de las raíces añadidas.
         *
         * @param system gestor con las autoridades de Java
         * @param added gestor con las raíces añadidas
         */
        Combined(X509ExtendedTrustManager system, X509ExtendedTrustManager added) {
            this.system = system;
            this.added = added;
        }

        /** Comprobación que se intenta con cada gestor. */
        @FunctionalInterface
        private interface Check {
            /**
             * Comprueba la cadena con un gestor.
             *
             * @param manager gestor que la comprueba
             * @throws CertificateException si ese gestor no confía en la cadena
             */
            void run(X509ExtendedTrustManager manager) throws CertificateException;
        }

        /**
         * Acepta si alguno de los dos gestores acepta.
         *
         * @param check comprobación
         * @throws CertificateException si ninguno de los dos acepta (con el error de Java)
         */
        private void either(Check check) throws CertificateException {
            try {
                check.run(system);
            } catch (CertificateException e) {
                try {
                    check.run(added);
                } catch (CertificateException ignored) {
                    throw e;
                }
            }
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            either(m -> m.checkServerTrusted(chain, authType));
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket)
                throws CertificateException {
            either(m -> m.checkServerTrusted(chain, authType, socket));
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
                throws CertificateException {
            either(m -> m.checkServerTrusted(chain, authType, engine));
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            system.checkClientTrusted(chain, authType);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket)
                throws CertificateException {
            system.checkClientTrusted(chain, authType, socket);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
                throws CertificateException {
            system.checkClientTrusted(chain, authType, engine);
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            var all = new ArrayList<>(Arrays.asList(system.getAcceptedIssuers()));
            all.addAll(Arrays.asList(added.getAcceptedIssuers()));
            return all.toArray(X509Certificate[]::new);
        }
    }
}
