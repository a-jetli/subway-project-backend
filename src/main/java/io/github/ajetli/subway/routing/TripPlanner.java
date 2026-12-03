package io.github.ajetli.subway.routing;

import io.github.ajetli.subway.alerts.ClosedTrack;
import io.github.ajetli.subway.routing.Journey.Leg;
import io.github.ajetli.subway.routing.Journey.LegType;
import io.github.ajetli.subway.schedule.Direction;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.StopTime;
import io.github.ajetli.subway.schedule.Trip;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Plans a trip the way a rider wants it. RaptorPlanner finds the soonest arrival. This adds three rules:
 * never use closed track, leave as late as possible without arriving later, and look further ahead when
 * there's nothing soon.
 */
public class TripPlanner {

    // Nearly every trip is found in the first window. The second covers a station with no trains for hours,
    // such as one closed overnight for track work: the answer is then the first train in the morning.
    private static final List<Duration> SEARCH_WINDOWS = List.of(Duration.ofHours(5), Duration.ofHours(24));

    // Leaving later must not turn a comfortable change into a sprint.
    private static final int SPARE_SECONDS_PER_CHANGE = 180;

    private final TransitNetwork network;
    private final RaptorPlanner raptor;

    public TripPlanner(TransitNetwork network) {
        this.network = network;
        this.raptor = new RaptorPlanner(network);
    }

    public TripPlan plan(Set<String> originStationIds, Set<String> destinationStationIds, Instant askedFor, ClosedTrack closedTrack) {
        Instant departure = Timetable.roundUpToWholeSecond(askedFor);
        Search search = new Search(originStationIds, destinationStationIds, departure);
        List<Journey> openJourneys = search.run(closedTrack);
        if (closedTrack.isEmpty()) {
            return new TripPlan(openJourneys, List.of());
        }
        List<Journey> journeysIfNothingWereClosed = search.run(ClosedTrack.NONE);
        List<String> headlines = closuresOn(journeysIfNothingWereClosed, closedTrack);
        if (openJourneys.isEmpty() || openJourneys.get(0).longestWait().isLong()) {
            // The timetable may have dropped the trains already, leaving no closed journey to find the reason on.
            long departureSeconds = departure.getEpochSecond();
            addNew(closedTrack.reasonsAt(originStationIds, routeIdsAt(originStationIds), departureSeconds), headlines);
            addNew(closedTrack.reasonsAt(destinationStationIds, routeIdsAt(destinationStationIds), departureSeconds), headlines);
        }
        return new TripPlan(openJourneys, headlines);
    }

    private Set<String> routeIdsAt(Set<String> stationIds) {
        Set<String> routeIds = new HashSet<>();
        Schedule schedule = network.schedule();
        for (String stationId : stationIds) {
            routeIds.addAll(schedule.routeIdsAt(stationId));
        }
        return routeIds;
    }

    /** The headlines for closures on the journeys a rider would otherwise have been given. */
    private List<String> closuresOn(List<Journey> journeys, ClosedTrack closedTrack) {
        List<String> headlines = new ArrayList<>();
        for (Journey journey : journeys) {
            for (Leg leg : journey.legs()) {
                if (leg.type() == LegType.RIDE && closedTrack.hasClosuresOn(leg.routeId())) {
                    addHeadlines(leg, closedTrack, headlines);
                }
            }
        }
        return headlines;
    }

    // Walks the ride stop by stop. Its clock time at each stop comes from the time it left the boarding station.
    private void addHeadlines(Leg leg, ClosedTrack closedTrack, List<String> headlines) {
        Schedule schedule = network.schedule();
        Trip trip = schedule.findTrip(leg.tripId()).orElseThrow();
        Direction direction = trip.direction();
        List<StopTime> stops = schedule.stopTimesForTrip(leg.tripId());
        long startOfServiceDay = Long.MIN_VALUE;
        for (int index = 0; index < stops.size() - 1; index++) {
            StopTime stop = stops.get(index);
            String fromStationId = schedule.stationIdOf(stop.stopId());
            String toStationId = schedule.stationIdOf(stops.get(index + 1).stopId());
            if (fromStationId.equals(leg.fromStationId())) {
                startOfServiceDay = leg.departure().getEpochSecond() - stop.departureSecondsAfterMidnight();
            }
            if (fromStationId.equals(leg.toStationId())) {
                return;
            }
            boolean hasBoarded = startOfServiceDay != Long.MIN_VALUE;
            if (hasBoarded) {
                long time = startOfServiceDay + stop.departureSecondsAfterMidnight();
                addNew(closedTrack.reasonsBlocked(leg.routeId(), direction, fromStationId, toStationId, time), headlines);
            }
        }
    }

    private static void addNew(List<String> candidates, List<String> headlines) {
        for (String candidate : candidates) {
            if (!headlines.contains(candidate)) {
                headlines.add(candidate);
            }
        }
    }

    /** One rider's question, asked of the planner several times: with and without closures, and leaving later. */
    private class Search {

        private final Set<String> originStationIds;
        private final Set<String> destinationStationIds;
        private final Instant departure;

        Search(Set<String> originStationIds, Set<String> destinationStationIds, Instant departure) {
            this.originStationIds = originStationIds;
            this.destinationStationIds = destinationStationIds;
            this.departure = departure;
        }

        List<Journey> run(ClosedTrack closedTrack) {
            for (Duration window : SEARCH_WINDOWS) {
                Timetable timetable = new Timetable(network, departure, window, closedTrack);
                List<Journey> journeys = raptor.plan(timetable, originStationIds, destinationStationIds, departure);
                if (!journeys.isEmpty()) {
                    return leavingAsLateAsPossible(journeys, timetable);
                }
            }
            return List.of();
        }

        private List<Journey> leavingAsLateAsPossible(List<Journey> journeys, Timetable timetable) {
            List<Journey> later = new ArrayList<>();
            for (Journey journey : journeys) {
                later.add(leavingAsLateAsPossible(journey, timetable));
            }
            return later;
        }

        private Journey leavingAsLateAsPossible(Journey journey, Timetable timetable) {
            if (journey.rides() == 0) {
                return journey;
            }
            Journey comfortable = latestDeparture(journey, timetable, SPARE_SECONDS_PER_CHANGE);
            if (comfortable != null) {
                return comfortable;
            }
            // Some connection is tight even when leaving now. Keep the plan, unless it means a long wait:
            // then a tight change beats hours on a platform.
            if (journey.longestWait().isLong()) {
                return latestDeparture(journey, timetable, 0);
            }
            return journey;
        }

        /**
         * The journey that arrives at the same time with the same number of trains and leaves latest, or null if
         * none keeps that many spare seconds. Leaving later never gets you there sooner, so it can halve the
         * range of possible departures at each look, the way you'd find a word in a dictionary.
         */
        private Journey latestDeparture(Journey journey, Timetable timetable, int spareSeconds) {
            Journey best = journeyLeavingAt(departure.getEpochSecond(), journey, timetable, spareSeconds);
            if (best == null) {
                return null;
            }
            long works = departure.getEpochSecond();
            long tooLate = journey.arrival().getEpochSecond();
            while (tooLate - works > 1) {
                long middle = (works + tooLate) / 2;
                Journey candidate = journeyLeavingAt(middle, journey, timetable, spareSeconds);
                if (candidate == null) {
                    tooLate = middle;
                } else {
                    works = middle;
                    best = candidate;
                }
            }
            return best.askedFor(departure);
        }

        private Journey journeyLeavingAt(long epochSecond, Journey wanted, Timetable timetable, int spareSeconds) {
            Instant leaving = Instant.ofEpochSecond(epochSecond);
            List<Journey> journeys = raptor.plan(timetable, originStationIds, destinationStationIds, leaving, spareSeconds);
            for (Journey journey : journeys) {
                boolean usesNoMoreTrains = journey.rides() <= wanted.rides();
                if (usesNoMoreTrains && !journey.arrival().isAfter(wanted.arrival())) {
                    return journey;
                }
            }
            return null;
        }
    }
}
