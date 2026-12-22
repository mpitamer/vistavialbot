/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.persistence;

import es.vistavial.ports.ActivityLog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.EnumSet;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Registro de consultas en un fichero de texto, con una línea por consulta en columnas alineadas.
 * Se abre con cualquier editor (Bloc de notas incluido).
 *
 * <p>Contiene datos personales (identificador y nombre de usuario de Telegram), así que solo debe poder
 * leerlo
 * el usuario del sistema que ejecuta el bot.
 * Se comprueba antes de cada escritura, y se corrige si hace falta: el fichero puede venir de otro equipo o
 * haber heredado permisos de su carpeta.
 * Si no se puede garantizar, no se anota nada; el bot sigue funcionando.
 *
 * <p>Al llegar a {@link #MAX_BYTES} pasa a llamarse {@code consultas.anterior.txt}, que sustituye al que
 * hubiera, y
 * se empieza otro: nadie puede llenar el disco a base de consultas.
 */
public final class ActivityFile implements ActivityLog {

    /** Registro de la clase. */
    private static final Logger log = LoggerFactory.getLogger(ActivityFile.class);
    /** Formato de cada línea: fecha y hora, identificador, alias y consulta. */
    private static final String ROW = "%-19s  %-12s  %-24s  %s";
    /** Fecha y hora de cada consulta, en la zona del equipo. */
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** Tamaño a partir del cual se empieza un fichero nuevo. */
    static final long MAX_BYTES = 5_000_000;
    /** Longitud máxima de la consulta: lo justo para saber qué se pidió. */
    private static final int MAX_REQUEST = 80;

    /** Fichero del registro. */
    private final Path file;
    /** Zona horaria de las fechas. */
    private final ZoneId zone;
    /** Protege el fichero y dice si lo ha conseguido. */
    private final Protector protector;
    /** Ya se avisó de que no se puede escribir: no se repite el aviso en cada consulta. */
    private boolean warned;

    /** Deja un fichero accesible solo para su propietario. */
    @FunctionalInterface
    interface Protector {
        /**
         * Protege el fichero.
         *
         * @param file fichero
         * @return {@code true} si solo puede acceder su propietario
         * @throws IOException si el sistema rechaza la consulta o el cambio
         */
        boolean protect(Path file) throws IOException;
    }

    /**
     * Crea el registro; el fichero se crea con la primera consulta.
     *
     * @param file fichero del registro
     * @param zone zona horaria de las fechas
     */
    public ActivityFile(Path file, ZoneId zone) {
        this(file, zone, ActivityFile::protect);
    }

    /**
     * Crea el registro con otra forma de proteger el fichero (para las pruebas).
     *
     * @param file fichero del registro
     * @param zone zona horaria de las fechas
     * @param protector protege el fichero antes de cada escritura
     */
    ActivityFile(Path file, ZoneId zone, Protector protector) {
        this.file = file;
        this.zone = zone;
        this.protector = protector;
    }

    @Override
    public synchronized void record(Instant at, long user, String username, String request) {
        try {
            if (Files.exists(file) && Files.size(file) >= MAX_BYTES) {
                Files.move(file, previous(file), StandardCopyOption.REPLACE_EXISTING);
            }
            if (Files.notExists(file)) {
                create();
            }
            if (!protector.protect(file)) {
                warnOnce("No se puede dejar el registro de consultas {} accesible solo para su propietario; no se"
                        + " anota ninguna consulta mientras tanto", null);
                return;
            }
            String alias = username == null || username.isBlank() ? "—" : "@" + username;
            String what = request.length() > MAX_REQUEST ? request.substring(0, MAX_REQUEST - 1) + "…" : request;
            String line = ROW.formatted(TIME.format(at.atZone(zone)), user, alias,
                    what.replaceAll("[\\s\\p{Cc}]+", " "));
            Files.writeString(file, line + System.lineSeparator(), StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        } catch (IOException e) {
            warnOnce("No se puede escribir el registro de consultas {}: {}", e);
        }
    }

    /**
     * Fichero con las consultas anteriores: {@code consultas.txt} → {@code consultas.anterior.txt}.
     *
     * @param file fichero del registro
     * @return su versión anterior, en la misma carpeta
     */
    static Path previous(Path file) {
        return file.resolveSibling(file.getFileName().toString().replaceFirst("(\\.[^.]*)?$", ".anterior$1"));
    }

    /**
     * Avisa en el registro del bot una sola vez, sin datos de las consultas.
     *
     * @param message mensaje, con el fichero y la causa como parámetros
     * @param cause causa, o {@code null}
     */
    private void warnOnce(String message, IOException cause) {
        if (!warned) {
            log.warn(message, file, cause == null ? "" : cause.toString());
            warned = true;
        }
    }

    /**
     * Crea el fichero con la cabecera de las columnas, que no lleva datos personales.
     *
     * @throws IOException si no se puede crear
     */
    private void create() throws IOException {
        Path dir = file.toAbsolutePath().getParent();
        if (dir != null) {
            Files.createDirectories(dir);
        }
        String header = ROW.formatted("Fecha y hora", "Usuario", "Alias", "Consulta");
        Files.writeString(file, header + System.lineSeparator() + "-".repeat(header.length() + 20)
                + System.lineSeparator(), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
    }

    /**
     * Deja el fichero accesible solo para su propietario, si no lo estaba, y lo comprueba.
     *
     * @param file fichero
     * @return {@code true} si solo puede acceder su propietario
     * @throws IOException si el sistema rechaza la consulta o el cambio
     */
    static boolean protect(Path file) throws IOException {
        if (!isOwnerOnly(file)) {
            ownerOnly(file);
        }
        return isOwnerOnly(file);
    }

    /**
     * Indica si solo el propietario puede acceder al fichero: en Windows, todas las entradas de su lista de
     * control de acceso son suyas; en Linux y macOS, ni el grupo ni los demás tienen permisos.
     *
     * @param file fichero
     * @return {@code true} si solo puede acceder su propietario
     * @throws IOException si no se pueden leer los permisos
     */
    static boolean isOwnerOnly(Path file) throws IOException {
        var acl = Files.getFileAttributeView(file, AclFileAttributeView.class);
        if (acl != null) {
            var owner = acl.getOwner();
            var entries = acl.getAcl();
            return !entries.isEmpty() && entries.stream().allMatch(e -> e.principal().equals(owner));
        }
        var posix = Files.getFileAttributeView(file, PosixFileAttributeView.class);
        return posix == null || PosixFilePermissions.toString(posix.readAttributes().permissions())
                .substring(3).equals("------");
    }

    /**
     * Deja el fichero accesible solo para su propietario: en Windows, con una lista de control de acceso que
     * solo le incluye a él; en Linux y macOS, con permisos {@code rw-------}.
     *
     * @param file fichero
     * @throws IOException si el sistema rechaza el cambio
     */
    static void ownerOnly(Path file) throws IOException {
        var acl = Files.getFileAttributeView(file, AclFileAttributeView.class);
        if (acl != null) {
            var owner = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
            acl.setAcl(List.of(owner));
            return;
        }
        var posix = Files.getFileAttributeView(file, PosixFileAttributeView.class);
        if (posix != null) {
            posix.setPermissions(PosixFilePermissions.fromString("rw-------"));
        }
    }
}
