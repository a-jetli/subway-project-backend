package io.github.ajetli.subway.alerts;

import io.github.ajetli.subway.schedule.Direction;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Finds the closures in MTA's subway alerts feed (the JSON version).
 *
 * The standard GTFS-realtime "effect" field is always UNKNOWN_EFFECT here. What an alert means is in MTA's own
 * alert_type: "Suspended" or "Part Suspended", with "Planned - " in front for planned work. Everything else
 * ("Delays", "Reroute", "Planned - Stops Skipped") leaves the line running, so it closes nothing.
 */
public class ClosedTrackParser {

    private static final Set<String> WHOLE_LINE_TYPES = Set.of("Suspended", "Planned - Suspended");
    private static final Set<String> PART_LINE_TYPES = Set.of("Part Suspended", "Planned - Part Suspended");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ClosedTrackParser() {
    }

    public static ClosedTrack parse(byte[] alertsJson) {
        List<Closure> closures = new ArrayList<>();
        for (JsonNode entity : JSON.readTree(alertsJson).path("entity")) {
            addClosures(entity.path("alert"), closures);
        }
        return new ClosedTrack(closures);
    }

    private static void addClosures(JsonNode alert, List<Closure> closures) {
        String type = alert.path("transit_realtime.mercury_alert").path("alert_type").asString("");
        boolean isWholeLine = WHOLE_LINE_TYPES.contains(type);
        if (!isWholeLine && !PART_LINE_TYPES.contains(type)) {
            return;
        }
        JsonNode activePeriods = alert.path("active_period");
        String text = headline(alert);
        for (String routeId : routeIdsIn(alert)) {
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
            for (JsonNode period : activePeriods) {
                long from = period.path("start").asLong(0);
                long until = period.path("end").asLong(Long.MAX_VALUE);
                closures.add(new Closure(routeId, isWholeLine, onlyDirection, closedAt, from, until, text));
            }
        }
    }

    private static Set<String> routeIdsIn(JsonNode alert) {
        Set<String> routeIds = new TreeSet<>();
        for (JsonNode informed : alert.path("informed_entity")) {
            if (informed.has("route_id")) {
                routeIds.add(informed.path("route_id").asString());
            }
        }
        return routeIds;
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

    private static String headline(JsonNode alert) {
        for (JsonNode translation : alert.path("header_text").path("translation")) {
            if (translation.path("language").asString("").equals("en")) {
                return translation.path("text").asString("");
            }
        }
        return "";
    }
}
