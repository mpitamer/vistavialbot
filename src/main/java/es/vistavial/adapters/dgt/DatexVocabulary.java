/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 Moisés Pita Merino
 */
package es.vistavial.adapters.dgt;

import es.vistavial.domain.IncidentType;
import java.util.Collection;
import java.util.Locale;
import java.util.Set;

/**
 * Clasifica los códigos DATEX II de una incidencia en una {@link IncidentType}.
 *
 * <p>Las traducciones de cada código para el usuario están en los ficheros {@code messages_*.properties}, con claves
 * {@code datex.<código>}.
 */
public final class DatexVocabulary {

    /** Códigos de corte de la vía o de una calzada. */
    private static final Set<String> CLOSURE = Set.of("roadclosed", "carriagewayclosures", "carriagewayclosed",
            "roadclosure", "closedpermanentlyforthewinter", "roadblocked");
    /** Códigos de retención. */
    private static final Set<String> CONGESTION = Set.of("slowtraffic", "stationarytraffic", "queuingtraffic",
            "heavytraffic", "trafficjam", "stopandgo", "abnormaltraffic");
    /** Códigos de vialidad invernal. */
    private static final Set<String> WINTER = Set.of("snowfall", "snowonroad", "ice", "icyroad", "blackice", "frost",
            "snowchainsmandatory", "snowchainsorsnowtyresmandatory", "usesnowchains", "winterequipmentmandatory",
            "snowchainsrecommended", "freezingrain", "hail", "sleet", "blizzard", "snowdrifts", "slushonroad");
    /** Códigos de meteorología adversa. */
    private static final Set<String> WEATHER = Set.of("fog", "densefog", "visibilityreduced", "strongwinds",
            "crosswinds", "gusts", "heavyrain", "badweather", "rain", "flooding", "sandstorm", "smoke", "poorenvironment");
    /** Códigos de obstáculos en la vía. */
    private static final Set<String> OBSTACLE = Set.of("objectontheroad", "obstructionontheroad", "rockfalls",
            "landslips", "forestfire", "fire", "fallentrees", "animalonroad", "damagedroadsurface",
            "roadsurfaceinpoorcondition", "oilonroad", "shedload", "mud", "debris", "peopleonroadway",
            "animalspresent", "obstruction", "environmentalobstruction", "infrastructuredamageobstruction");
    /** Códigos de vehículos detenidos o especiales. */
    private static final Set<String> VEHICLE = Set.of("vehiclestuck", "brokendownvehicle", "vehicleonfire",
            "vehiclewithoverwideload", "abnormalload", "slowvehicle", "vehicleobstruction");
    /** Códigos de obras y mantenimiento. */
    private static final Set<String> ROADWORKS = Set.of("roadworks", "maintenancework", "constructionwork",
            "resurfacingwork", "roadmaintenance", "repairwork", "newroadworkslayout", "treeandvegetationcuttingwork",
            "clearingaction", "grasscuttingwork", "roadsideworks");
    /** Códigos de restricciones de circulación. */
    private static final Set<String> RESTRICTION = Set.of("laneclosures", "narrowlanes", "lanesdeviated",
            "singlealternatelinetraffic", "speedrestrictioninoperation", "contraflow", "donotusespecifiedlanesorcarriageways",
            "useofspecifiedlanesorcarriagewaysallowed", "noovertaking", "overtakingprohibited",
            "weightrestrictioninoperation", "heightrestrictioninoperation", "widthrestrictioninoperation",
            "intermittentshorttermclosures", "lanesblocked", "roadpartiallyobstructed",
            "carriagewaypartiallyobstructed");

    /** Clase de utilidades: no se instancia. */
    private DatexVocabulary() {
    }

    /**
     * Elige la categoría de mayor impacto que corresponde a alguno de los códigos (un corte prevalece sobre unas obras,
     * por ejemplo).
     *
     * @param codes códigos DATEX II de la incidencia, sin distinguir mayúsculas
     * @return la categoría, o {@link IncidentType#OTHER} si ningún código es conocido
     */
    public static IncidentType classify(Collection<String> codes) {
        var normalised = codes.stream().map(c -> c.toLowerCase(Locale.ROOT)).toList();
        if (normalised.stream().anyMatch(CLOSURE::contains)) {
            return IncidentType.CLOSURE;
        }
        if (normalised.stream().anyMatch(c -> c.contains("accident") || c.contains("collision"))) {
            return IncidentType.ACCIDENT;
        }
        if (normalised.stream().anyMatch(CONGESTION::contains)) {
            return IncidentType.CONGESTION;
        }
        if (normalised.stream().anyMatch(c -> WINTER.contains(c) || c.contains("snow") || c.contains("chain"))) {
            return IncidentType.WINTER;
        }
        if (normalised.stream().anyMatch(WEATHER::contains)) {
            return IncidentType.WEATHER;
        }
        if (normalised.stream().anyMatch(OBSTACLE::contains)) {
            return IncidentType.OBSTACLE;
        }
        if (normalised.stream().anyMatch(VEHICLE::contains)) {
            return IncidentType.VEHICLE;
        }
        if (normalised.stream().anyMatch(ROADWORKS::contains)) {
            return IncidentType.ROADWORKS;
        }
        if (normalised.stream().anyMatch(RESTRICTION::contains)) {
            return IncidentType.RESTRICTION;
        }
        return IncidentType.OTHER;
    }
}
