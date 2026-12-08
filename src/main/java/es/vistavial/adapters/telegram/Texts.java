/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.telegram;

import java.text.NumberFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.MissingResourceException;
import java.util.ResourceBundle;

/**
 * Textos de la interfaz en el idioma del usuario ({@code messages_es.properties},
 * {@code messages_en.properties}).
 *
 * <p>Los marcadores {@code {0}}, {@code {1}}… se sustituyen literalmente; los argumentos deben llegar ya
 * escapados para HTML cuando proceda (véase {@link Views#html(String)}).
 */
public final class Texts {

    /** Zona horaria de las horas que se muestran y de las alertas. */
    public static final ZoneId MADRID = ZoneId.of("Europe/Madrid");
    /** Textos en español. */
    public static final Texts ES = new Texts("es");
    /** Textos en inglés. */
    public static final Texts EN = new Texts("en");

    /** Textos del idioma. */
    private final ResourceBundle bundle;
    /** Textos en español, para las claves que falten en el idioma. */
    private final ResourceBundle fallback;
    /** Configuración regional del idioma (formato de los números). */
    private final Locale locale;
    /** Formato {@code HH:mm} en hora peninsular. */
    private final DateTimeFormatter clock = DateTimeFormatter.ofPattern("HH:mm").withZone(MADRID);
    /** Formato {@code dd/MM HH:mm} en hora peninsular. */
    private final DateTimeFormatter dateTime;

    /**
     * Carga los textos del idioma; las claves que falten se toman del español.
     *
     * @param language código del idioma
     */
    private Texts(String language) {
        this.locale = Locale.of(language);
        this.bundle = ResourceBundle.getBundle("messages", locale, ResourceBundle.Control.getNoFallbackControl(
                ResourceBundle.Control.FORMAT_PROPERTIES));
        this.fallback = ResourceBundle.getBundle("messages", Locale.of("es"),
                ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES));
        this.dateTime = DateTimeFormatter.ofPattern("dd/MM HH:mm").withZone(MADRID);
    }

    /**
     * Textos del idioma indicado (inglés o, por defecto, español).
     *
     * @param language código del idioma ({@code en}, {@code es}…); {@code null} o desconocido equivale a
     * español
     * @return los textos
     */
    public static Texts of(String language) {
        return "en".equalsIgnoreCase(language) ? EN : ES;
    }

    /**
     * Código del idioma: {@code es} o {@code en}.
     *
     * @return el código
     */
    public String language() {
        return locale.getLanguage();
    }

    /**
     * {@code true} si existe el texto {@code key} en este idioma o en español.
     *
     * @param key clave del texto
     * @return {@code true} si existe
     */
    public boolean has(String key) {
        return bundle.containsKey(key) || fallback.containsKey(key);
    }

    /**
     * Texto de {@code key} con los argumentos sustituidos.
     * La sustitución es literal, sin {@link java.text.MessageFormat}: los apóstrofos no se duplican en los
     * textos.
     *
     * @param key clave del texto
     * @param args valores de los marcadores {@code {0}}, {@code {1}}…, en orden
     * @return el texto, o la propia clave si no existe en el idioma ni en español
     */
    public String get(String key, Object... args) {
        String text;
        try {
            text = bundle.getString(key);
        } catch (MissingResourceException e) {
            text = fallback.containsKey(key) ? fallback.getString(key) : key;
        }
        for (int i = 0; i < args.length; i++) {
            text = text.replace("{" + i + "}", String.valueOf(args[i]));
        }
        return text;
    }

    /**
     * Número con el formato del idioma (coma o punto decimal) y hasta {@code maxFractionDigits} decimales.
     *
     * @param value número
     * @param maxFractionDigits decimales como máximo
     * @return el número formateado
     */
    private String decimal(double value, int maxFractionDigits) {
        if (!Double.isFinite(value)) {
            return "?";
        }
        var format = NumberFormat.getNumberInstance(locale);
        format.setMaximumFractionDigits(maxFractionDigits);
        format.setMinimumFractionDigits(0);
        format.setGroupingUsed(Math.abs(value) >= 10_000);
        return format.format(value);
    }

    /**
     * Distancia u otra magnitud con un decimal como máximo ({@code 1,2} / {@code 1.2}).
     *
     * @param value número
     * @return el número formateado
     */
    public String number(double value) {
        return decimal(value, 1);
    }

    /**
     * Punto kilométrico con hasta tres decimales, sin ceros finales ({@code 25,3}, {@code 101,45}).
     *
     * @param value punto kilométrico
     * @return el PK formateado
     */
    public String pk(double value) {
        return decimal(value, 3);
    }

    /**
     * Número entero con separador de miles.
     *
     * @param value número
     * @return el número formateado
     */
    public String integer(long value) {
        return NumberFormat.getIntegerInstance(locale).format(value);
    }

    /**
     * Hora peninsular en formato {@code HH:mm}.
     *
     * @param time instante
     * @return la hora
     */
    public String clock(Instant time) {
        return clock.format(time);
    }

    /**
     * «08:15» si es hoy; «02/12 08:15» en otro caso.
     *
     * @param time instante que se muestra
     * @param now instante actual
     * @return la hora, con la fecha si no es de hoy
     */
    public String when(Instant time, Instant now) {
        LocalDate day = time.atZone(MADRID).toLocalDate();
        return day.equals(now.atZone(MADRID).toLocalDate()) ? get("time.today", clock(time)) : dateTime.format(time);
    }

    /**
     * Antigüedad legible: «ahora», «4 min», «3 h», «2 días».
     *
     * @param time instante del dato
     * @param now instante actual
     * @return la antigüedad
     */
    public String age(Instant time, Instant now) {
        long minutes = Math.max(0, Duration.between(time, now).toMinutes());
        if (minutes < 1) {
            return get("age.now");
        }
        if (minutes < 60) {
            return get("age.minutes", minutes);
        }
        if (minutes < 48 * 60) {
            return get("age.hours", minutes / 60);
        }
        return get("age.days", minutes / (60 * 24));
    }
}
