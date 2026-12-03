package io.github.ajetli.subway.alerts;

import io.github.ajetli.subway.schedule.Direction;
import java.util.Map;
import java.util.Set;

/**
 * One line, or part of one, that an MTA alert says is closed for one stretch of time.
 *
 * @param wholeLine     true when the line doesn't run at all
 * @param onlyDirection for a whole line: the closed direction, or null for both
 * @param closedAt      for part of a line: each listed station, and the directions trains don't leave it in
 * @param from          epoch seconds
 * @param until         epoch seconds. Long.MAX_VALUE when the alert gives no end
 * @param text          MTA's own headline, for the rider
 */
record Closure(
        String routeId,
        boolean wholeLine,
        Direction onlyDirection,
        Map<String, Set<Direction>> closedAt,
        long from,
        long until,
        String text) {

    boolean isActive(long time) {
        return from <= time && time < until;
    }

    boolean affects(Set<String> stationIds, Set<String> routeIds) {
        if (wholeLine && routeIds.contains(routeId)) {
            return true;
        }
        for (String stationId : stationIds) {
            if (closedAt.containsKey(stationId)) {
                return true;
            }
        }
        return false;
    }

    /** Whether a train on this line leaving one station for the next at this time would run through the closure. */
    boolean blocks(Direction direction, String fromStationId, String toStationId, long departure) {
        if (!isActive(departure)) {
            return false;
        }
        if (wholeLine) {
            return onlyDirection == null || onlyDirection == direction;
        }
        if (closedAt.size() == 1) {
            // A single station, like the end of the 7 at Flushing-Main St: no train in a closed direction goes there
            // or comes from there.
            Set<Direction> fromDirections = closedAt.getOrDefault(fromStationId, Set.of());
            Set<Direction> toDirections = closedAt.getOrDefault(toStationId, Set.of());
            return fromDirections.contains(direction) || toDirections.contains(direction);
        }
        // The stations at the edge of a closure are listed too, sometimes for one direction and sometimes for both.
        // Trains still reach an edge from outside, so a hop is closed only if it leaves a listed station, in a listed
        // direction, for another listed station.
        Set<Direction> closedDirections = closedAt.getOrDefault(fromStationId, Set.of());
        return closedDirections.contains(direction) && closedAt.containsKey(toStationId);
    }
}
