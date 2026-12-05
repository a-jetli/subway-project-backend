package io.github.ajetli.subway.routing;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * A planned trip from one station complex or place to another: rides and walks, in order.
 *
 * @param askedFor  when the rider wanted to leave
 * @param departure when they have to leave: the first ride or walk
 */
public record Journey(Instant askedFor, Instant departure, Instant arrival, int rides, List<Leg> legs) {

    private static final Duration LONG_WAIT = Duration.ofMinutes(30);

    /**
     * One ride or walk. For a ride, directionLabel is the platform sign text at the boarding station
     * ("1 Downtown"), headsign is the last stop, tripId is the schedule trip, and stops lists every station
     * from boarding to getting off. For a walk those are null, and stops is empty. A walk to or from the
     * rider's own place has null for that end's station ID and name.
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
            Instant arrival,
            List<RideStop> stops) {
    }

    /** One station a ride passes, and when the train is there: it leaves the first, and arrives at the rest. */
    public record RideStop(String stationId, String stationName, Instant time) {
    }

    public enum LegType {
        RIDE,
        WALK
    }

    /** Standing still at one station, before leaving or between two legs. stationName is null at the rider's place. */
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

    /**
     * From a place, the same journey with the walk to the first train moved later, so it ends as that train leaves.
     * Leaving the place later changes no train and no change between trains. Any other journey comes back as is.
     */
    Journey walkingOutJustInTime() {
        if (legs.size() < 2) {
            return this;
        }
        Leg walk = legs.get(0);
        Leg firstRide = legs.get(1);
        boolean startsAtAPlace = walk.type() == LegType.WALK && walk.fromStationId() == null;
        if (!startsAtAPlace || firstRide.type() != LegType.RIDE) {
            return this;
        }
        Duration idle = Duration.between(walk.arrival(), firstRide.departure());
        if (!idle.isPositive()) {
            return this;
        }
        Leg laterWalk = new Leg(LegType.WALK, null, null, null, null,
                null, null, walk.departure().plus(idle),
                walk.toStationId(), walk.toStationName(), walk.arrival().plus(idle), walk.stops());
        List<Leg> newLegs = new ArrayList<>(legs);
        newLegs.set(0, laterWalk);
        return new Journey(askedFor, laterWalk.departure(), arrival, rides, newLegs);
    }

    Journey askedFor(Instant newAskedFor) {
        return new Journey(newAskedFor, departure, arrival, rides, legs);
    }

    public Duration duration() {
        return Duration.between(departure, arrival);
    }
}
