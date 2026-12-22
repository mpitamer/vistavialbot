/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.dgt;

import java.io.InputStream;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Lector XML en streaming (StAX) para publicaciones DATEX II y documentos similares.
 *
 * <p>Recorre el documento una sola vez y, por cada elemento «fila» (por ejemplo {@code device} o
 * {@code situation}), recoge sus valores en un {@link Row} que se transforma con una función de mapeo.
 * Así se procesan ficheros de varios megabytes sin cargar el árbol completo en memoria.
 */
public final class DatexReader {

    /** Ámbitos que se registran como prefijo para distinguir, por ejemplo, el PK inicial ({@code from}) del final. */
    private static final Set<String> SCOPES = Set.of("from", "to", "generalPublicComment", "comment",
            "locationDescription");

    /** Fábrica de analizadores, segura frente a XXE y reutilizable entre hilos. */
    private static final XMLInputFactory FACTORY = createFactory();
    /** Registros máximos de una publicación; la mayor tiene unos 2.500. */
    static final int MAX_ROWS = 20_000;

    /** Clase de utilidades: no se instancia. */
    private DatexReader() {
    }

    /**
     * Crea el analizador StAX con las entidades externas y los DTD desactivados, para que un documento
     * malicioso no pueda leer ficheros locales ni hacer peticiones (ataques XXE).
     *
     * @return el analizador configurado
     */
    private static XMLInputFactory createFactory() {
        var factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.IS_COALESCING, true);
        return factory;
    }

    /**
     * Resultado de una lectura: filas interpretadas y fecha de publicación del documento.
     *
     * @param <T> tipo de las filas interpretadas
     * @param rows filas interpretadas, en el orden del documento
     * @param published fecha de publicación del documento, o {@code null} si no la indica
     */
    public record Batch<T>(List<T> rows, Instant published) {
    }

    /**
     * Valores de una fila.
     * Cada texto se guarda con varias claves: su nombre local ({@code roadName}), con el padre
     * ({@code roadInformation/roadName}) y con el ámbito más cercano ({@code from.kilometerPoint}).
     * Los atributos usan {@code elemento@atributo}.
     */
    public static final class Row {
        /** Valores de la fila por clave, en orden de aparición. */
        private final Map<String, List<String>> values = new LinkedHashMap<>();
        /** Subfilas (p. ej. cada {@code situationRecord} de una {@code situation}), con sus propios valores. */
        private final List<Row> parts = new ArrayList<>();

        /** Crea una fila vacía; la rellena el lector. */
        Row() {
        }

        /**
         * Subfilas de la fila, en orden de aparición.
         * Cada valor de una subfila también figura en la fila completa, así que quien no necesite
         * distinguirlas puede ignorarlas.
         *
         * @return las subfilas (lista vacía si no se pidieron o no hay)
         */
        public List<Row> parts() {
            return parts;
        }

        /**
         * Añade un valor a la clave; los textos vacíos se ignoran.
         * Los textos se limpian ({@link ExternalText#clean}); los atributos (identificadores) y las
         * direcciones
         * de las cámaras solo se recortan.
         *
         * @param key clave
         * @param value texto del elemento
         */
        void add(String key, String value) {
            if (value != null && !value.isBlank()) {
                boolean raw = key.indexOf('@') >= 0 || key.endsWith("deviceUrl") || key.endsWith("link");
                values.computeIfAbsent(key, k -> new ArrayList<>())
                        .add(raw ? ExternalText.limit(value.strip()) : ExternalText.clean(value.strip()));
            }
        }

        /**
         * Primer valor de la primera clave presente, o cadena vacía.
         *
         * @param keys claves, por orden de preferencia
         * @return el valor, o cadena vacía
         */
        public String first(String... keys) {
            for (String key : keys) {
                List<String> list = values.get(key);
                if (list != null) {
                    return list.getFirst();
                }
            }
            return "";
        }

        /**
         * Todos los valores de la clave, en orden de aparición (lista vacía si no hay).
         *
         * @param key clave
         * @return los valores
         */
        public List<String> all(String key) {
            return values.getOrDefault(key, List.of());
        }

        /**
         * Primer valor numérico de las claves indicadas, o {@code NaN} si no hay ninguno o no es un número.
         *
         * @param keys claves, por orden de preferencia
         * @return el número, o {@code NaN}
         */
        public double number(String... keys) {
            return parseNumber(first(keys));
        }

        @Override
        public String toString() {
            return values.toString();
        }
    }

    /**
     * Convierte un número con punto o coma decimal, sin separador de miles; devuelve {@code NaN} si el texto
     * está vacío o no es válido.
     *
     * @param text texto; puede ser {@code null}
     * @return el número, o {@code NaN}
     */
    public static double parseNumber(String text) {
        if (text == null || text.isBlank()) {
            return Double.NaN;
        }
        try {
            return Double.parseDouble(text.strip().replace(',', '.'));
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    /**
     * Interpreta una fecha ISO 8601 con zona ({@code Z} o un desfase como {@code +01:00}); devuelve
     * {@code null} si no es válida o no indica la zona.
     *
     * @param text texto; puede ser {@code null}
     * @return el instante, o {@code null}
     */
    public static Instant parseInstant(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(text.strip()).toInstant();
        } catch (RuntimeException e) {
            try {
                return Instant.parse(text.strip());
            } catch (RuntimeException ignored) {
                return null;
            }
        }
    }

    /**
     * Nombre sin el prefijo de espacio de nombres: {@code "sit:Accident"} → {@code "Accident"}.
     *
     * @param qualified nombre con prefijo o sin él
     * @return lo que sigue al último {@code :}, o el nombre entero si no lo hay
     */
    static String localName(String qualified) {
        return qualified.substring(qualified.lastIndexOf(':') + 1);
    }

    /**
     * Lee el documento.
     *
     * @param <T> tipo de las filas interpretadas
     * @param in          contenido XML
     * @param rowElement  nombre local del elemento que delimita cada fila
     * @param publication nombre local o {@code xsi:type} que debe aparecer para aceptar el documento
     * @param mapper      transforma una fila; devuelve {@code null} para descartarla
     * @return las filas interpretadas y la fecha de publicación
     * @throws XMLStreamException si el documento no es del tipo esperado o ninguna fila es interpretable
     */
    public static <T> Batch<T> read(InputStream in, String rowElement, String publication, Function<Row, T> mapper)
            throws XMLStreamException {
        return read(in, rowElement, null, publication, mapper);
    }

    /**
     * Lee el documento distinguiendo además, dentro de cada fila, las subfilas {@code partElement} (véase
     * {@link Row#parts()}).
     * Así se pueden evaluar por separado, por ejemplo, la vigencia de cada registro de una situación.
     *
     * @param <T> tipo de las filas interpretadas
     * @param in contenido XML
     * @param rowElement nombre local del elemento que delimita cada fila
     * @param partElement nombre local del elemento que delimita cada subfila, o {@code null} para no
     * distinguirlas
     * @param publication nombre local o {@code xsi:type} que debe aparecer para aceptar el documento
     * @param mapper transforma una fila; devuelve {@code null} para descartarla
     * @return las filas interpretadas y la fecha de publicación
     * @throws XMLStreamException si el documento no es del tipo esperado o ninguna fila es interpretable
     */
    public static <T> Batch<T> read(InputStream in, String rowElement, String partElement, String publication,
            Function<Row, T> mapper) throws XMLStreamException {
        var xml = FACTORY.createXMLStreamReader(in);
        var reading = new Reading<>(xml, rowElement, partElement, publication, mapper);
        try {
            while (xml.hasNext()) {
                switch (xml.next()) {
                    case XMLStreamConstants.START_ELEMENT -> reading.start();
                    case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> reading.text.append(xml.getText());
                    case XMLStreamConstants.END_ELEMENT -> reading.end();
                    default -> {
                        // Comentarios, instrucciones de proceso, etc.
                    }
                }
            }
        } finally {
            xml.close();
        }
        if (!reading.recognised) {
            throw new XMLStreamException("El documento no es una publicación " + publication);
        }
        if (reading.rowsSeen > 0 && reading.result.isEmpty()) {
            throw new XMLStreamException("Ningún registro interpretable de " + reading.rowsSeen);
        }
        return new Batch<>(List.copyOf(reading.result), reading.published);
    }

    /**
     * Estado de una lectura: los elementos abiertos, la fila y la subfila en curso y lo ya interpretado.
     *
     * @param <T> tipo de las filas interpretadas
     */
    private static final class Reading<T> {
        /** Documento que se lee. */
        private final XMLStreamReader xml;
        /** Elemento que delimita cada fila. */
        private final String rowElement;
        /** Elemento que delimita cada subfila, o {@code null}. */
        private final String partElement;
        /** Nombre o {@code xsi:type} que identifica el tipo de documento. */
        private final String publication;
        /** Transformación de cada fila. */
        private final Function<Row, T> mapper;
        /** Elementos abiertos, del más interno al más externo. */
        private final Deque<String> path = new ArrayDeque<>();
        /** Texto del elemento en curso. */
        final StringBuilder text = new StringBuilder();
        /** Filas interpretadas. */
        final List<T> result = new ArrayList<>();
        /** Fila en curso, o {@code null} fuera de una fila. */
        private Row row;
        /** Subfila en curso, o {@code null}. */
        private Row part;
        /** Profundidad del elemento fila en curso. */
        private int rowDepth;
        /** Profundidad del elemento subfila en curso. */
        private int partDepth;
        /** Filas encontradas, interpretables o no. */
        int rowsSeen;
        /** Ha aparecido el nombre o el tipo de la publicación esperada. */
        boolean recognised;
        /** Fecha de publicación del documento, o {@code null} si no la indica. */
        Instant published;

        /**
         * Prepara la lectura.
         *
         * @param xml documento
         * @param rowElement elemento que delimita cada fila
         * @param partElement elemento que delimita cada subfila, o {@code null}
         * @param publication nombre o {@code xsi:type} esperado
         * @param mapper transformación de cada fila
         */
        Reading(XMLStreamReader xml, String rowElement, String partElement, String publication,
                Function<Row, T> mapper) {
            this.xml = xml;
            this.rowElement = rowElement;
            this.partElement = partElement;
            this.publication = publication;
            this.mapper = mapper;
        }

        /**
         * Apertura de un elemento: puede reconocer el documento o empezar una fila o subfila.
         *
         * @throws XMLStreamException si hay más de {@link #MAX_ROWS} registros
         */
        void start() throws XMLStreamException {
            String tag = xml.getLocalName();
            path.push(tag);
            text.setLength(0);
            if (isPublication(tag)) {
                recognised = true;
            }
            if (row == null && tag.equals(rowElement)) {
                row = new Row();
                rowDepth = path.size();
                rowsSeen++;
                if (rowsSeen > MAX_ROWS) {
                    throw new XMLStreamException("Más de " + MAX_ROWS + " registros");
                }
            }
            if (row != null && part == null && tag.equals(partElement)) {
                part = new Row();
                partDepth = path.size();
            }
            if (row != null) {
                addAttributes(tag);
            }
        }

        /**
         * Indica si el elemento que se abre es la publicación esperada, por su nombre o por su
         * {@code xsi:type}.
         *
         * @param tag nombre local del elemento
         * @return {@code true} si identifica el documento
         */
        private boolean isPublication(String tag) {
            String type = xml.getAttributeValue("http://www.w3.org/2001/XMLSchema-instance", "type");
            return tag.equalsIgnoreCase(publication) || type != null && localName(type).equalsIgnoreCase(publication);
        }

        /**
         * Copia los atributos del elemento que se abre en la fila y, si la hay, en la subfila, con clave
         * «elemento@atributo».
         *
         * @param tag nombre local del elemento
         */
        private void addAttributes(String tag) {
            for (int i = 0; i < xml.getAttributeCount(); i++) {
                String key = tag + "@" + xml.getAttributeLocalName(i);
                row.add(key, xml.getAttributeValue(i));
                if (part != null) {
                    part.add(key, xml.getAttributeValue(i));
                }
            }
        }

        /** Cierre de un elemento: registra su texto y, si cierra la fila o la subfila, la completa. */
        void end() {
            String tag = path.pop();
            String value = text.toString().strip();
            text.setLength(0);
            if (row == null) {
                if (tag.equals("publicationTime")) {
                    published = parseInstant(value);
                }
                return;
            }
            record(row, path, rowDepth, tag, value);
            if (part != null) {
                record(part, path, partDepth, tag, value);
                if (path.size() + 1 == partDepth) {
                    row.parts.add(part);
                    part = null;
                }
            }
            if (path.size() + 1 == rowDepth) {
                addMapped(result, mapper, row);
                row = null;
            }
        }
    }

    /**
     * Registra el texto de un elemento en la fila con sus claves: nombre local, «padre/nombre» y, si está
     * dentro de un ámbito de {@link #SCOPES}, «ámbito.nombre».
     *
     * @param row fila en la que se registra
     * @param path     elementos abiertos, del más interno al más externo
     * @param rowDepth profundidad del elemento fila, para no buscar ámbitos fuera de ella
     * @param tag nombre local del elemento
     * @param value texto del elemento
     */
    private static void record(Row row, Deque<String> path, int rowDepth, String tag, String value) {
        if (value.isEmpty()) {
            return;
        }
        row.add(tag, value);
        String parent = path.peek();
        if (parent != null) {
            row.add(parent + "/" + tag, value);
        }
        int depth = path.size();
        for (String ancestor : path) {
            if (depth-- < rowDepth) {
                break;
            }
            if (SCOPES.contains(ancestor)) {
                row.add(ancestor + "." + tag, value);
                break;
            }
        }
    }

    /**
     * Transforma una fila y la añade al resultado.
     * Las filas con datos incoherentes se descartan sin interrumpir la lectura del resto del documento.
     *
     * @param <T> tipo de las filas interpretadas
     * @param result lista de resultados
     * @param mapper transformación de la fila
     * @param row fila leída
     */
    private static <T> void addMapped(List<T> result, Function<Row, T> mapper, Row row) {
        try {
            T item = mapper.apply(row);
            if (item != null) {
                result.add(item);
            }
        } catch (IllegalArgumentException ignored) {
            // Registro con datos incoherentes (coordenadas fuera de rango, etc.): se descarta.
        }
    }
}
