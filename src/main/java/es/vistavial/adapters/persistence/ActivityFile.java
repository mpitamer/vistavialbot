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
 * <p>Contiene datos personales (identificador y nombre de usuario de Telegram), así que al crearlo se deja
 * accesible solo para el usuario del sistema que ejecuta el bot.
 */
public final class ActivityFile implements ActivityLog {

    /** Registro de la clase. */
    private static final Logger log = LoggerFactory.getLogger(ActivityFile.class);
    /** Formato de cada línea: fecha y hora, identificador, alias y consulta. */
    private static final String ROW = "%-19s  %-12s  %-24s  %s";
    /** Fecha y hora de cada consulta, en la zona del equipo. */
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** Longitud máxima de la consulta: lo justo para saber qué se pidió. */
    private static final int MAX_REQUEST = 80;

    /** Fichero del registro. */
    private final Path file;
    /** Zona horaria de las fechas. */
    private final ZoneId zone;
    /** Ya se avisó de que no se puede escribir: no se repite el aviso en cada consulta. */
    private boolean warned;

    /**
     * Crea el registro; el fichero se crea con la primera consulta.
     *
     * @param file fichero del registro
     * @param zone zona horaria de las fechas
     */
    public ActivityFile(Path file, ZoneId zone) {
        this.file = file;
        this.zone = zone;
    }

    @Override
    public synchronized void record(Instant at, long user, String username, String request) {
        try {
            if (Files.notExists(file)) {
                create();
            }
            String alias = username == null || username.isBlank() ? "—" : "@" + username;
            String what = request.length() > MAX_REQUEST ? request.substring(0, MAX_REQUEST - 1) + "…" : request;
            String line = ROW.formatted(TIME.format(at.atZone(zone)), user, alias, what.replaceAll("\\s+", " "));
            Files.writeString(file, line + System.lineSeparator(), StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        } catch (IOException e) {
            if (!warned) {
                log.warn("No se puede escribir el registro de consultas {}: {}", file, e.toString());
                warned = true;
            }
        }
    }

    /**
     * Crea el fichero con la cabecera de las columnas y lo deja accesible solo para su propietario.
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
        ownerOnly(file);
    }

    /**
     * Deja el fichero accesible solo para su propietario: en Windows, con una lista de control de acceso que
     * solo le incluye a él; en Linux y macOS, con permisos {@code rw-------}.
     *
     * @param file fichero recién creado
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
