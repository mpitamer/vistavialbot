/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.application;

import es.vistavial.domain.GeoPoint;
import es.vistavial.domain.Municipality;
import es.vistavial.domain.Region;
import es.vistavial.domain.Roads;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Los municipios de España, para buscar lo que hay cerca de uno por su nombre.
 *
 * <p>La lista va incluida en el programa ({@code municipios.tsv}): la relación oficial del INE, con las
 * coordenadas y los nombres en otras lenguas de Wikidata (dominio público).
 * La búsqueda no distingue mayúsculas, tildes, guiones ni apóstrofos; admite los nombres en castellano,
 * catalán, euskera y gallego («Donostia», «San Sebastián»); el artículo inicial es opcional («Coruña»,
 * «Hospitalet»), y basta con el principio del nombre si tiene al menos 3 letras.
 */
public final class Municipalities {

    /** Artículos que pueden preceder al nombre (castellano, catalán, gallego, balear y aranés). */
    private static final Set<String> ARTICLES =
            Set.of("a", "o", "as", "os", "el", "la", "los", "las", "l", "lo", "els", "les", "es", "sa", "ses", "era");
    /** Longitud mínima de un texto para buscar por el principio del nombre. */
    private static final int MIN_PREFIX = 3;
    /** Longitud máxima del texto que se busca. */
    private static final int MAX_QUERY = 60;
    /** Lo que no es letra ni cifra (guiones, apóstrofos, barras…), que cuenta como espacio. */
    private static final Pattern NOT_ALPHANUMERIC = Pattern.compile("[^\\p{L}\\p{N}]+");

    /**
     * Municipio con las formas normalizadas de todos sus nombres.
     *
     * @param municipality el municipio
     * @param keys sus nombres normalizados ({@link #normalize(String)}), con y sin artículo
     */
    private record Entry(Municipality municipality, Set<String> keys) {
    }

    /** Municipios, en el orden del fichero. */
    private final List<Entry> entries;
    /** Municipios por código del INE. */
    private final Map<String, Municipality> byCode = new HashMap<>();
    /** Municipios de cada comunidad con organismo de tráfico propio. */
    private final Map<Region, List<Municipality>> byRegion = new EnumMap<>(Region.class);

    /**
     * Crea el buscador con la lista ya leída.
     *
     * @param entries municipios con sus nombres normalizados
     */
    private Municipalities(List<Entry> entries) {
        this.entries = entries;
        for (Entry e : entries) {
            Municipality m = e.municipality();
            byCode.put(m.code(), m);
            Region.ofProvince(m.province())
                    .ifPresent(r -> byRegion.computeIfAbsent(r, k -> new ArrayList<>()).add(m));
        }
    }

    /**
     * Lista incluida en el programa, que se lee la primera vez que se usa.
     *
     * @return el buscador con todos los municipios de España
     */
    public static Municipalities spain() {
        return Holder.SPAIN;
    }

    /** Carga diferida y segura entre hilos: la lista se lee la primera vez que se usa {@link #spain()}. */
    private static final class Holder {
        /** La lista de España. */
        static final Municipalities SPAIN = load();

        /** No se instancia: solo contiene la lista. */
        private Holder() {
        }
    }

    /**
     * Lee {@code municipios.tsv} del JAR.
     *
     * @return el buscador
     * @throws IllegalStateException si el recurso falta
     * @throws java.io.UncheckedIOException si no se puede leer
     */
    private static Municipalities load() {
        var stream = Municipalities.class.getResourceAsStream("/municipios.tsv");
        if (stream == null) {
            throw new IllegalStateException("Falta la lista de municipios (municipios.tsv)");
        }
        try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            return parse(reader.lines().toList());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Lee la lista: una línea por municipio con sus campos separados por tabuladores (código, nombre,
     * provincia, latitud, longitud, habitantes y, si los hay, otros nombres separados por {@code |}).
     * Las líneas en blanco y las que empiezan por {@code #} se ignoran.
     *
     * @param lines líneas de la lista
     * @return los municipios
     * @throws RuntimeException si una línea no tiene ese formato (le faltan campos o un número no es válido)
     */
    static Municipalities parse(List<String> lines) {
        var entries = new ArrayList<Entry>();
        for (String line : lines) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] f = line.split("\t", -1);
            var m = new Municipality(f[0], f[1], f[2], new GeoPoint(Double.parseDouble(f[3]), Double.parseDouble(f[4])),
                    Integer.parseInt(f[5]));
            var keys = new LinkedHashSet<String>();
            var names = new ArrayList<String>(List.of(m.name()));
            if (f.length > 6 && !f[6].isEmpty()) {
                names.addAll(List.of(f[6].split("\\|")));
            }
            for (String name : names) {
                String key = normalize(name);
                keys.add(key);
                keys.add(withoutArticle(key));
            }
            entries.add(new Entry(m, Set.copyOf(keys)));
        }
        return new Municipalities(List.copyOf(entries));
    }

    /**
     * Número de municipios.
     *
     * @return el número de municipios
     */
    public int size() {
        return entries.size();
    }

    /**
     * Municipio por su código del INE.
     *
     * @param code código de cinco cifras
     * @return el municipio, o vacío si no existe
     */
    public Optional<Municipality> get(String code) {
        return Optional.ofNullable(byCode.get(code));
    }

    /**
     * Municipio de la comunidad más próximo al punto.
     *
     * @param point posición
     * @param region comunidad
     * @return el municipio, o vacío si no hay ninguno de esa comunidad
     */
    public Optional<Municipality> nearest(GeoPoint point, Region region) {
        return byRegion.getOrDefault(region, List.of()).stream()
                .min(Comparator.comparingDouble(m -> point.distanceKm(m.point())));
    }

    /**
     * Municipios cuyo nombre coincide con el texto, de más a menos habitantes.
     * Si alguno coincide entero, solo esos; si no, los que empiezan por el texto (de 3 letras o más).
     *
     * @param text nombre escrito por el usuario
     * @return los municipios encontrados, quizá ninguno
     */
    public List<Municipality> search(String text) {
        String query = normalize(text);
        if (query.length() < 2 || query.length() > MAX_QUERY) {
            return List.of();
        }
        var queries = new LinkedHashSet<>(List.of(query, withoutArticle(query)));
        var exact = matching(e -> e.keys().stream().anyMatch(queries::contains));
        if (!exact.isEmpty() || query.length() < MIN_PREFIX) {
            return exact;
        }
        return matching(e -> e.keys().stream().anyMatch(k -> queries.stream().anyMatch(k::startsWith)));
    }

    /**
     * Municipios que cumplen la condición, de más a menos poblado (y por nombre si empatan).
     *
     * @param filter condición sobre el municipio y sus nombres
     * @return los municipios encontrados
     */
    private List<Municipality> matching(Predicate<Entry> filter) {
        return entries.stream().filter(filter).map(Entry::municipality)
                .sorted(Comparator.comparingInt(Municipality::population).reversed()
                        .thenComparing(Municipality::name))
                .toList();
    }

    /**
     * Minúsculas sin tildes, con guiones, apóstrofos y barras como espacios: «L'Hospitalet» → «l hospitalet».
     *
     * @param text texto escrito por el usuario o nombre de la lista
     * @return el texto normalizado
     */
    static String normalize(String text) {
        return NOT_ALPHANUMERIC.matcher(Roads.fold(text)).replaceAll(" ").strip();
    }

    /**
     * El texto sin el artículo inicial («a coruna» → «coruna»), o igual si no lo lleva.
     *
     * @param key texto normalizado
     * @return el texto sin artículo
     */
    private static String withoutArticle(String key) {
        int space = key.indexOf(' ');
        return space > 0 && ARTICLES.contains(key.substring(0, space)) ? key.substring(space + 1) : key;
    }
}
