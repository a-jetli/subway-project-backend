package io.github.ajetli.subway.alerts;

import io.github.ajetli.subway.schedule.Direction;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * Finds the closures in one alert from MTA's subway alerts feed (the JSON version). AlertParser calls it for each alert.
 *
 * The standard GTFS-realtime "effect" field is always UNKNOWN_EFFECT here. What an alert means is in MTA's own
 * alert_type: "Suspended" or "Part Suspended", with "Planned - " in front for planned work. Everything else
 * ("Delays", "Reroute", "Planned - Stops Skipped") leaves the line running, so it closes nothing.
 */
public class ClosedTrackParser {

    private static final Set<String> WHOLE_LINE_TYPES = Set.of("Suspended", "Planned - Suspended");
    private static final Set<String> PART_LINE_TYPES = Set.of("Part Suspended", "Planned - Part Suspended");

    private ClosedTrackParser() {
    }

    static void addClosures(JsonNode alert, String type, String text, List<String> routeIds,
            List<ActivePeriod> activePeriods, List<Closure> closures) {
        boolean isWholeLine = WHOLE_LINE_TYPES.contains(type);
        if (!isWholeLine && !PART_LINE_TYPES.contains(type)) {
            return;
        }
        for (String routeId : routeIds) {
            Map<String, Set<Direction>> closedAt = stationsListedFor(routeId, alert);
            if (!isWholeLine && closedAt.isEmpty()) {
                // A part closure with no stations listed closes nothing: we can't tell which part, and closing the
                // whole line would close open track.
                continue;
            }
            Direction onlyDirection = onlyDirectionFor(routeId, alert);
            if (activePeriods.isEmpty()) {
                // Per GTFS-realtime, an alert with no active_period stays active while it is in the feed.
                closures.add(new Closure(routeId, isWholeLine, onlyDirection, closedAt, 0, Long.MAX_VALUE, text));
                continue;
            }
            for (ActivePeriod period : activePeriods) {
                long from = period.start().getEpochSecond();
                long until = Long.MAX_VALUE;
                if (!period.isOpenEnded()) {
                    until = period.end().getEpochSecond();
                }
                closures.add(new Closure(routeId, isWholeLine, onlyDirection, closedAt, from, until, text));
            }
        }
    }

    private static Map<String, Set<Direction>> stationsListedFor(String routeId, JsonNode alert) {
        Map<String, Set<Direction>> directionsByStationId = new HashMap<>();
        for (JsonNode informed : alert.path("informed_entity")) {
            boolean isThisLine = informed.path("route_id").asString("").equals(routeId);
            if (isThisLine && informed.has("stop_id")) {
                String stationId = informed.path("stop_id").asString();
                Set<Direction> directions = directionsByStationId.get(stationId);
                if (directions == null) {
                    directions = EnumSet.noneOf(Direction.class);
                    directionsByStationId.put(stationId, directions);
                }
                directions.addAll(directionsOf(informed));
            }
        }
        return directionsByStationId;
    }

    // In MTA's data, direction 0 is always north and 1 is always south. No direction means both.
    private static Set<Direction> directionsOf(JsonNode informed) {
        if (!informed.has("direction_id")) {
            return EnumSet.allOf(Direction.class);
        }
        if (informed.path("direction_id").asInt() == 1) {
            return EnumSet.of(Direction.SOUTH);
        }
        return EnumSet.of(Direction.NORTH);
    }

    /** The one direction every entry for this line names, or null if they cover both. */
    private static Direction onlyDirectionFor(String routeId, JsonNode alert) {
        Set<Direction> directions = EnumSet.noneOf(Direction.class);
        for (JsonNode informed : alert.path("informed_entity")) {
            if (informed.path("route_id").asString("").equals(routeId)) {
                directions.addAll(directionsOf(informed));
            }
        }
        if (directions.size() == 1) {
            return directions.iterator().next();
        }
        return null;
    }
}
