package io.github.ajetli.subway.routing;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * A planned trip from one station complex to another: rides and walks, in order.
 *
 * @param askedFor  when the rider wanted to leave
 * @param departure when they have to leave: the first ride or walk
 */
public record Journey(Instant askedFor, Instant departure, Instant arrival, int rides, List<Leg> legs) {

    private static final Duration LONG_WAIT = Duration.ofMinutes(30);

    /**
     * One ride or walk. For a ride, directionLabel is the platform sign text at the boarding station
     * ("1 Downtown"), headsign is the last stop, and tripId is the schedule trip. For a walk those are null.
     */
    public record Leg(
            LegType type,
            String routeId,
            String directionLabel,
            String headsign,
            String tripId,
            String fromStationId,
            String fromStationName,
            Instant departure,
            String toStationId,
            String toStationName,
            Instant arrival) {
    }

    public enum LegType {
        RIDE,
        WALK
    }

    /** Standing still at one station, before leaving or between two legs. */
    public record Wait(String stationName, Instant from, Instant until) {

        public Duration length() {
            return Duration.between(from, until);
        }

        public boolean isLong() {
            return length().compareTo(LONG_WAIT) > 0;
        }
    }

    /** The longest wait, counting the one before leaving. Zero long when there are no legs. */
    public Wait longestWait() {
        Wait longest = new Wait("", askedFor, askedFor);
        Instant waitingSince = askedFor;
        for (Leg leg : legs) {
            Wait wait = new Wait(leg.fromStationName(), waitingSince, leg.departure());
            if (wait.length().compareTo(longest.length()) > 0) {
                longest = wait;
            }
            waitingSince = leg.arrival();
        }
        return longest;
    }

    Journey askedFor(Instant newAskedFor) {
        return new Journey(newAskedFor, departure, arrival, rides, legs);
    }

    public Duration duration() {
        return Duration.between(departure, arrival);
    }
}
