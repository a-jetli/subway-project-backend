package io.github.ajetli.subway.arrivals;

import io.github.ajetli.subway.schedule.Direction;
import java.time.Instant;

/**
 * One train due at one platform.
 *
 * @param directionLabel the platform sign text for the train's direction, like "Downtown". Null if MTA's
 *                       stations file doesn't list the station
 * @param tripId       the live ID for a LIVE or UNASSIGNED arrival, the schedule trip ID for a SCHEDULED one
 * @param delaySeconds live time minus scheduled time; positive is late. Null when there's nothing
 *                     to compare: a SCHEDULED arrival, or a live train with no schedule match
 */
public record Arrival(
        String routeId,
        Direction direction,
        String directionLabel,
        String headsign,
        String platformId,
        Instant time,
        TimeSource source,
        String tripId,
        Long delaySeconds) {
}
