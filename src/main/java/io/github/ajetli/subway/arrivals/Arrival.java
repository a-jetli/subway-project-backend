package io.github.ajetli.subway.arrivals;

import io.github.ajetli.subway.schedule.Direction;
import java.time.Instant;

/**
 * One train due at one platform.
 *
 * @param directionLabel the platform sign text for the train's direction, like "Downtown". Null if MTA's
 *                       stations file doesn't list the station
 * @param lastStationId  the parent station ID where this trip ends, from the live feed when live or unassigned,
 *                       or from the timetable when scheduled. Null if the end stop is unknown
 * @param departureTime  when the train leaves the platform: the live or scheduled departure, or the arrival
 *                       time when MTA gives no departure. Riders can board until then
 * @param tripId         the live ID for a LIVE or UNASSIGNED arrival, the schedule trip ID for a SCHEDULED one
 * @param delaySeconds   live time minus scheduled time; positive is late. Null when there's nothing
 *                       to compare: a SCHEDULED arrival, or a live train with no schedule match
 */
public record Arrival(
        String routeId,
        Direction direction,
        String directionLabel,
        String headsign,
        String lastStationId,
        String platformId,
        Instant time,
        Instant departureTime,
        TimeSource source,
        String tripId,
        Long delaySeconds) {
}
