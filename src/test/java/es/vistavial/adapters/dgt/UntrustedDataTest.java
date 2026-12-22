/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.dgt;

import static es.vistavial.TestData.resource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import es.vistavial.domain.Camera;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;
import javax.xml.stream.XMLStreamException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Fuentes de datos manipuladas: direcciones, textos y nombres que no se deben aceptar tal cual. */
class UntrustedDataTest {

    /** Los textos externos no pueden llevar enlaces ni menciones que Telegram haría pulsables. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "Pague en https://multas.example/pagar?x=1 ya | Pague en [enlace eliminado] ya",
        "Entre en WWW.multas.zip | Entre en [enlace eliminado]",
        "Más en dgt-multas.com/pagar, gracias | Más en [enlace eliminado] gracias",
        "Escriba a t.me/estafa | Escriba a [enlace eliminado]",
        "tg://resolve?domain=x | [enlace eliminado]",
        "Vaya a multas.zip | Vaya a multas. zip",
        "Router 192.168.1.1/admin | Router [enlace eliminado]",
        "Hable con @estafador | Hable con @ estafador"})
    void removesLinksAndMentions(String text, String expected) {
        assertEquals(expected, ExternalText.clean(text));
    }

    /** Los textos normales de los paneles y del parte se conservan. */
    @ParameterizedTest
    @ValueSource(strings = {"A-6 PK 12.5 A 14,3", "12.12.2026 10:30", "S. NOGUERA 9m", "@H 300 M", "CORTADO. DESVÍO",
        "VELOCIDAD 80 · RETENCIÓN 3 km", "PIL·LARI", "km/h: 100"})
    void keepsOrdinaryTexts(String text) {
        assertEquals(text, ExternalText.clean(text));
    }

    /** Quita los caracteres invisibles, que esconderían un enlace, y recorta los textos enormes. */
    @Test
    void removesInvisibleCharactersAndTrimsHugeTexts() {
        assertEquals("[enlace eliminado]", ExternalText.clean("mul\u200Btas\u202E.com"));
        assertEquals(ExternalText.MAX_LENGTH, ExternalText.clean("x".repeat(100_000)).length());
        String label = ExternalText.label("Á:" + "ñ😀".repeat(50));
        assertTrue(label.getBytes(StandardCharsets.UTF_8).length <= ExternalText.MAX_LABEL_BYTES, label);
        assertFalse(label.contains(":") || label.contains("\uFFFD"), label);
    }

    /** Solo se aceptan imágenes de los servidores de tráfico conocidos, en su puerto habitual. */
    @ParameterizedTest
    @CsvSource({"https://etraffic.dgt.es/1.jpg,true", "http://www.bizkaimove.com/camaras/cam1.jpg,true",
        "https://MCT.gencat.cat:443/x,true", "https://dgt.es.example.com/1.jpg,false",
        "https://falsadgt.es/1.jpg,false", "https://dgt.es@127.0.0.1/1.jpg,false", "http://127.0.0.1/1.jpg,false",
        "http://169.254.169.254/latest,false", "http://etraffic.dgt.es:8080/1.jpg,false", "file:///c:/x.jpg,false",
        "ftp://etraffic.dgt.es/1.jpg,false", "no es una dirección,false", "'',false"})
    void trustsOnlyKnownImageServers(String url, boolean trusted) {
        assertEquals(trusted, TrustedHosts.allows(url), url);
    }

    /** Lee las cámaras de prueba con un cambio en el documento. */
    private static List<Camera> cameras(String from, String to) throws Exception {
        String xml = new String(resource("cameras.xml").readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(xml.contains(from), from);
        return DgtParsers.cameras(stream(xml.replaceFirst(from, to))).rows();
    }

    /** Texto como flujo UTF-8. */
    private static InputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    /** Un registro manipulado no impide cargar el catálogo: se arregla o se descarta solo él. */
    @Test
    void oneBadRecordDoesNotSpoilTheCatalog() throws Exception {
        try (var feeds = new TrafficFeeds(new HttpFetcher(), new Properties())) {
            feeds.replaceCameras("cameras", cameras(">A-62<", ">A-99999999999<"));
            assertEquals(4, feeds.cameras().all().size(), "Un número de carretera absurdo");
            feeds.replaceCameras("cameras", cameras("https://etraffic.dgt.es/", "http://127.0.0.1/"));
            assertEquals(3, feeds.cameras().all().size(), "Una imagen en la red local");
        }
        assertEquals(3, cameras("id=\"176130\"", "id=\"a:b\"").size(), "Un identificador que rompería sus botones");
        assertEquals(3, cameras("id=\"176130\"", "id=\"" + "9".repeat(60) + "\"").size(), "O demasiado largo");
        assertEquals("BURGOS [enlace eliminado]",
                cameras(">BURGOS</loc:roadDestination>", ">BURGOS multas.com</loc:roadDestination>").getFirst()
                        .destination());
    }

    /** Una publicación con millones de registros se rechaza en lugar de llenar la memoria. */
    @Test
    void rejectsAFeedWithTooManyRecords() throws Exception {
        String xml = new String(resource("cameras.xml").readAllBytes(), StandardCharsets.UTF_8);
        int start = xml.indexOf("<ns2:device ");
        int end = xml.indexOf("</ns2:device>") + "</ns2:device>".length();
        String many = xml.substring(0, start)
                + "<ns2:device id=\"1\"></ns2:device>".repeat(DatexReader.MAX_ROWS + 1) + xml.substring(end);
        assertThrows(XMLStreamException.class, () -> DgtParsers.cameras(stream(many)));
    }
}
