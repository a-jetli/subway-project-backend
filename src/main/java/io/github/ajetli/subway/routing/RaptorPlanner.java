package io.github.ajetli.subway.routing;

import io.github.ajetli.subway.routing.Journey.Leg;
import io.github.ajetli.subway.routing.Journey.LegType;
import io.github.ajetli.subway.routing.Journey.RideStop;
import io.github.ajetli.subway.routing.Timetable.Run;
import io.github.ajetli.subway.routing.TransitNetwork.PatternStop;
import io.github.ajetli.subway.routing.TransitNetwork.Walk;
import io.github.ajetli.subway.schedule.Stop;
import io.github.ajetli.subway.schedule.StopTime;
import io.github.ajetli.subway.schedule.Trip;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * RAPTOR (Round-Based Public Transit Optimized Router, Delling, Pajor and Werneck, 2012).
 *
 * It works in rounds. Round 1 rides every line you can board at the start and notes the earliest time
 * each station can be reached. Round 2 boards again wherever round 1 improved a station, and so on.
 * After round k it knows the earliest arrival using at most k trains, so it returns one journey for each
 * number of rides that arrives sooner than fewer rides could: "no transfers, 8:31" and "one transfer, 8:24".
 *
 * Every journey takes at least one train. This is a transit app, so walking the whole way is never an answer
 * (owner, 2026-12-04), even when it would be faster.
 */
public class RaptorPlanner {

    private static final int MAX_RIDES = 8;

    private final TransitNetwork network;

    public RaptorPlanner(TransitNetwork network) {
        this.network = network;
    }

    /** Journeys from the origin to the destination, fewest rides first. Empty if none is found. */
    public List<Journey> plan(Timetable timetable, TripEnd origin, TripEnd destination, Instant departure) {
        return plan(timetable, origin, destination, departure, 0);
    }

    /** The same, but only using changes between trains that leave this many seconds to spare. */
    List<Journey> plan(Timetable timetable, TripEnd origin, TripEnd destination, Instant askedFor, int spareSeconds) {
        Instant departure = Timetable.roundUpToWholeSecond(askedFor);
        Search search = new Search(timetable, destination, spareSeconds);
        search.startAt(origin, departure.getEpochSecond());

        List<Journey> journeys = new ArrayList<>();
        for (int round = 1; round <= MAX_RIDES && search.hasStationsToScan(); round++) {
            Label bestArrival = search.runRound();
            if (bestArrival != null) {
                journeys.add(buildJourney(bestArrival, departure, round));
            }
        }
        return journeys;
    }

    private Journey buildJourney(Label end, Instant requestedDeparture, int rides) {
        List<Leg> legs = new ArrayList<>();
        Label label = end;
        while (label.previous() != null) {
            if (label.kind() == Label.Kind.RIDE) {
                legs.add(rideLeg(label));
            } else if (label.kind() == Label.Kind.WALK) {
                legs.add(walkLeg(label));
            }
            label = label.previous();
        }
        Collections.reverse(legs);
        Instant departure = requestedDeparture;
        if (!legs.isEmpty()) {
            departure = legs.get(0).departure();
        }
        return new Journey(requestedDeparture, departure, Instant.ofEpochSecond(end.time()), rides, legs);
    }

    private Leg rideLeg(Label label) {
        Run run = label.run();
        Trip trip = run.trip();
        String fromStationId = label.previous().stationId();
        String directionLabel = network.schedule().directionLabel(fromStationId, trip.direction()).orElse(null);
        Instant departure = Instant.ofEpochSecond(run.departures()[label.boardIndex()]);
        Instant arrival = Instant.ofEpochSecond(label.time());
        return new Leg(LegType.RIDE, trip.routeId(), directionLabel, trip.headsign(), trip.tripId(),
                fromStationId, stationName(fromStationId), departure, label.stationId(), arrival,
                rideStops(label));
    }

    // A pattern lists its trips' stations in stop_times order, so run index i is the trip's i-th stop time.
    private List<RideStop> rideStops(Label label) {
        Run run = label.run();
        List<StopTime> stopTimes = network.schedule().stopTimesForTrip(run.trip().tripId());
        List<RideStop> stops = new ArrayList<>();
        for (int index = label.boardIndex(); index <= label.alightIndex(); index++) {
            String stationId = network.schedule().stationIdOf(stopTimes.get(index).stopId());
            long time = run.arrivals()[index];
            if (index == label.boardIndex()) {
                time = run.departures()[index];
            }
            stops.add(new RideStop(stationId, stationName(stationId), Instant.ofEpochSecond(time)));
        }
        return stops;
    }

    private Leg walkLeg(Label label) {
        Label from = label.previous();
        return new Leg(LegType.WALK, null, null, null, null,
                from.stationId(), stationName(from.stationId()), Instant.ofEpochSecond(from.time()),
                label.stationId(), Instant.ofEpochSecond(label.time()), List.of());
    }

    /** Null for the rider's own place, which has no station. */
    private String stationName(String stationId) {
        if (stationId == null) {
            return null;
        }
        Optional<Stop> station = network.schedule().findStop(stationId);
        if (station.isEmpty()) {
            return stationId;
        }
        return station.get().name();
    }

    private record Label(Kind kind, String stationId, long time, Label previous, Run run, int boardIndex, int alightIndex) {

        enum Kind {
            /** Standing at an origin station, or the origin place, at the departure time. */
            START,
            /** Rode a train here. */
            RIDE,
            /** Walked here from the previous label's station or place. */
            WALK,
            /** Changed platforms inside the previous label's station, ready to board another train. */
            CHANGE
        }

        static Label start(String stationId, long time) {
            return new Label(Kind.START, stationId, time, null, null, -1, -1);
        }

        static Label ride(String stationId, long arrival, Label boardedFrom, Run run, int boardIndex, int alightIndex) {
            return new Label(Kind.RIDE, stationId, arrival, boardedFrom, run, boardIndex, alightIndex);
        }

        static Label walk(String stationId, long arrival, Label walkedFrom) {
            return new Label(Kind.WALK, stationId, arrival, walkedFrom, null, -1, -1);
        }

        static Label change(String stationId, long readyTime, Label arrivedBy) {
            return new Label(Kind.CHANGE, stationId, readyTime, arrivedBy, null, -1, -1);
        }
    }

    /** The state of one search. A new one per plan() call keeps searches from sharing labels. */
    private class Search {

        private final Timetable timetable;
        private final TripEnd destination;
        private final int spareSeconds;
        // Best label so far at each station for being ready to board a train (after a change or a walk).
        private final Map<String, Label> bestReady = new HashMap<>();
        // Earliest a train has pulled into each station, over every round so far.
        private final Map<String, Long> bestTrainArrival = new HashMap<>();
        // Ready labels set in the round just finished: where the next round may board.
        // Kept in the order they were added, so the same search always breaks ties the same way.
        private Map<String, Label> readyFromLastRound = new LinkedHashMap<>();
        private Label bestAtDestination;

        Search(Timetable timetable, TripEnd destination, int spareSeconds) {
            this.timetable = timetable;
            this.destination = destination;
            this.spareSeconds = spareSeconds;
        }

        /**
         * From a place, the rider walks only to the stations the place lists. Walking on through a transfer passage
         * would reach stations past the 800 m the owner set, as a second walk in a row.
         */
        void startAt(TripEnd origin, long departure) {
            if (origin.atPlace()) {
                Label place = Label.start(null, departure);
                for (String stationId : origin.stationIds()) {
                    long atStation = departure + origin.walkSeconds(stationId);
                    improveReady(Label.walk(stationId, atStation, place), readyFromLastRound);
                }
                return;
            }
            for (String stationId : origin.stationIds()) {
                improveReady(Label.start(stationId, departure), readyFromLastRound);
            }
            Map<String, Label> walkedTo = new LinkedHashMap<>();
            for (Label start : readyFromLastRound.values()) {
                walkFrom(start, 0, false, walkedTo);
            }
            readyFromLastRound.putAll(walkedTo);
        }

        boolean hasStationsToScan() {
            return !readyFromLastRound.isEmpty();
        }

        /** One round: ride one more train. Returns the journey's end label if it beat every earlier round. */
        Label runRound() {
            Label destinationBefore = bestAtDestination;
            Map<Pattern, Integer> patternsToScan = patternsThroughReadyStations();
            Map<String, Label> arrivedByTrain = new LinkedHashMap<>();
            for (Map.Entry<Pattern, Integer> entry : patternsToScan.entrySet()) {
                for (RunGroup runGroup : timetable.runGroups(entry.getKey())) {
                    rideThrough(entry.getKey(), runGroup, entry.getValue(), arrivedByTrain);
                }
            }

            Map<String, Label> readyThisRound = new LinkedHashMap<>();
            for (Label rideArrival : arrivedByTrain.values()) {
                int changeSeconds = network.changeSecondsAt(rideArrival.stationId());
                long readyTime = rideArrival.time() + changeSeconds + spareSeconds;
                improveReady(Label.change(rideArrival.stationId(), readyTime, rideArrival), readyThisRound);
                walkFrom(rideArrival, spareSeconds, true, readyThisRound);
            }
            readyFromLastRound = readyThisRound;

            if (bestAtDestination != destinationBefore) {
                return bestAtDestination;
            }
            return null;
        }

        /** For each pattern through a station that became ready last round, the earliest such station on it. */
        private Map<Pattern, Integer> patternsThroughReadyStations() {
            Map<Pattern, Integer> firstIndexByPattern = new LinkedHashMap<>();
            for (String stationId : readyFromLastRound.keySet()) {
                for (PatternStop patternStop : network.patternStopsAt(stationId)) {
                    Integer known = firstIndexByPattern.get(patternStop.pattern());
                    if (known == null || patternStop.index() < known) {
                        firstIndexByPattern.put(patternStop.pattern(), patternStop.index());
                    }
                }
            }
            return firstIndexByPattern;
        }

        /**
         * Rides the pattern from its first ready station to the end. At each station it first records where the
         * current train gets you, then checks whether a rider ready here could catch an earlier train instead.
         * Inside one run group an earlier train is never worse, which is what makes that swap safe.
         */
        private void rideThrough(Pattern pattern, RunGroup runGroup, int firstIndex, Map<String, Label> arrivedByTrain) {
            Run currentRun = null;
            Label boardedFrom = null;
            int boardIndex = -1;
            for (int index = firstIndex; index < pattern.stationIds().size(); index++) {
                String stationId = pattern.stationIds().get(index);
                if (runGroup.isClosedInto(index)) {
                    // No train in this group gets here from the station before. The rider isn't on one anymore.
                    currentRun = null;
                }
                if (currentRun != null) {
                    long arrival = currentRun.arrivals()[index];
                    recordTrainArrival(Label.ride(stationId, arrival, boardedFrom, currentRun, boardIndex, index), arrivedByTrain);
                }
                Label ready = readyFromLastRound.get(stationId);
                if (ready == null) {
                    continue;
                }
                boolean couldCatchEarlierTrain = currentRun == null || ready.time() <= currentRun.departures()[index];
                if (!couldCatchEarlierTrain) {
                    continue;
                }
                Run earliest = runGroup.firstLeaving(index, ready.time());
                // Two runs in a group can leave here at the same moment. The one firstLeaving picks is never
                // behind the current one further on, so any different run is worth switching to.
                if (earliest != null && earliest != currentRun) {
                    currentRun = earliest;
                    boardedFrom = ready;
                    boardIndex = index;
                }
            }
        }

        // Keeps a train arrival only if it beats every earlier arrival at this station and the best known
        // arrival at the destination: anything later can't lead to a better journey.
        private void recordTrainArrival(Label rideArrival, Map<String, Label> arrivedByTrain) {
            Long bestHere = bestTrainArrival.get(rideArrival.stationId());
            boolean beatsStation = bestHere == null || rideArrival.time() < bestHere;
            boolean beatsDestination = bestAtDestination == null || rideArrival.time() < bestAtDestination.time();
            if (!beatsStation || !beatsDestination) {
                return;
            }
            bestTrainArrival.put(rideArrival.stationId(), rideArrival.time());
            arrivedByTrain.put(rideArrival.stationId(), rideArrival);
            reachDestination(rideArrival);
        }

        private void walkFrom(Label arrival, int spareSecondsAfter, boolean canFinish, Map<String, Label> readyThisRound) {
            for (Walk walk : network.walksFrom(arrival.stationId())) {
                Label walked = Label.walk(walk.toStationId(), arrival.time() + walk.seconds(), arrival);
                // To a place, the walk out starts where the train stops, not after a transfer passage (see startAt).
                if (canFinish && !destination.atPlace()) {
                    reachDestination(walked);
                }
                // A walk ends at the platform, so without spare time the rider can board right away.
                Label ready = walked;
                if (spareSecondsAfter > 0) {
                    ready = Label.change(walked.stationId(), walked.time() + spareSecondsAfter, walked);
                }
                improveReady(ready, readyThisRound);
            }
        }

        private void reachDestination(Label arrival) {
            if (!destination.includes(arrival.stationId())) {
                return;
            }
            Label end = arrival;
            if (destination.atPlace()) {
                long atPlace = arrival.time() + destination.walkSeconds(arrival.stationId());
                end = Label.walk(null, atPlace, arrival);
            }
            if (bestAtDestination == null || end.time() < bestAtDestination.time()) {
                bestAtDestination = end;
            }
        }

        private void improveReady(Label ready, Map<String, Label> readyThisRound) {
            Label bestSoFar = bestReady.get(ready.stationId());
            if (bestSoFar != null && bestSoFar.time() <= ready.time()) {
                return;
            }
            bestReady.put(ready.stationId(), ready);
            readyThisRound.put(ready.stationId(), ready);
        }
    }
}
