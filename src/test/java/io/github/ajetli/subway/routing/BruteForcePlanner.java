package io.github.ajetli.subway.routing;

import io.github.ajetli.subway.alerts.ClosedTrack;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ServiceTime;
import io.github.ajetli.subway.schedule.StopTime;
import io.github.ajetli.subway.schedule.Transfer;
import io.github.ajetli.subway.schedule.Trip;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A slow, simple planner that gives the right answer, for checking the real ones.
 * It reads the Schedule itself and shares no code with TransitNetwork, Timetable or RaptorPlanner,
 * so a bug there can't hide here too. Each round rides every train in the timetable from end to end.
 */
class BruteForcePlanner {

    private static final int MAX_RIDES = 8;
    private static final long NEVER = Long.MAX_VALUE;

    /** One way to get there: how many trains, and the arrival in epoch seconds. */
    record Answer(int rides, long arrival) {
    }

    private record Stop(String stationId, long arrival, long departure, boolean closedAhead) {
    }

    private final List<List<Stop>> trains = new ArrayList<>();
    private final Map<String, Integer> changeSeconds = new HashMap<>();
    private final Map<String, Map<String, Integer>> walkSeconds = new HashMap<>();

    BruteForcePlanner(Schedule schedule, LocalDate day) {
        this(schedule, day, ClosedTrack.NONE);
    }

    BruteForcePlanner(Schedule schedule, LocalDate day, ClosedTrack closedTrack) {
        for (Trip trip : schedule.trips()) {
            for (LocalDate date : List.of(day.minusDays(1), day, day.plusDays(1))) {
                if (schedule.runsOn(trip.serviceId(), date)) {
                    trains.add(stopsOf(schedule, trip, date, closedTrack));
                }
            }
        }
        for (Transfer transfer : schedule.transfers()) {
            if (transfer.fromStopId().equals(transfer.toStopId())) {
                changeSeconds.put(transfer.fromStopId(), transfer.minTransferSeconds());
            } else {
                walkSeconds.computeIfAbsent(transfer.fromStopId(), key -> new HashMap<>())
                        .put(transfer.toStopId(), transfer.minTransferSeconds());
            }
        }
        schedule.complexes().forEach(complex -> {
            for (String from : complex.stationIds()) {
                for (String to : complex.stationIds()) {
                    if (!from.equals(to)) {
                        walkSeconds.computeIfAbsent(from, key -> new HashMap<>()).putIfAbsent(to, 300);
                    }
                }
            }
        });
        addChainedWalks();
    }

    /** A rider can walk A to B and then B to C, so every pair of stations gets its shortest walk (Floyd-Warshall). */
    private void addChainedWalks() {
        List<String> stations = new ArrayList<>(walkSeconds.keySet());
        for (String via : stations) {
            for (String from : stations) {
                Integer toVia = walkSeconds.get(from).get(via);
                if (from.equals(via) || toVia == null) {
                    continue;
                }
                for (Map.Entry<String, Integer> onward : walkSeconds.get(via).entrySet()) {
                    if (!onward.getKey().equals(from)) {
                        walkSeconds.get(from).merge(onward.getKey(), toVia + onward.getValue(), Math::min);
                    }
                }
            }
        }
    }

    private static List<Stop> stopsOf(Schedule schedule, Trip trip, LocalDate date, ClosedTrack closedTrack) {
        List<Stop> stops = new ArrayList<>();
        List<StopTime> stopTimes = schedule.stopTimesForTrip(trip.tripId());
        for (int index = 0; index < stopTimes.size(); index++) {
            StopTime stopTime = stopTimes.get(index);
            String stationId = schedule.stationIdOf(stopTime.stopId());
            long departure = ServiceTime.toInstant(date, stopTime.departureSecondsAfterMidnight()).getEpochSecond();
            boolean closedAhead = false;
            if (index < stopTimes.size() - 1) {
                String nextStationId = schedule.stationIdOf(stopTimes.get(index + 1).stopId());
                closedAhead = closedTrack.blocks(trip.routeId(), trip.direction(), stationId, nextStationId, departure);
            }
            stops.add(new Stop(stationId,
                    ServiceTime.toInstant(date, stopTime.arrivalSecondsAfterMidnight()).getEpochSecond(), departure, closedAhead));
        }
        return stops;
    }

    /** One answer per number of trains that arrives sooner than any smaller number can. */
    List<Answer> plan(Set<String> origins, Set<String> destinations, Instant departure, long latestFirstDeparture) {
        Map<String, Long> ready = new HashMap<>();
        for (String origin : origins) {
            ready.merge(origin, departure.getEpochSecond(), Math::min);
            walkFrom(origin, departure.getEpochSecond(), ready);
        }
        List<Answer> answers = new ArrayList<>();
        long best = NEVER;
        for (String destination : destinations) {
            best = Math.min(best, ready.getOrDefault(destination, NEVER));
        }
        if (best != NEVER) {
            answers.add(new Answer(0, best));
        }
        boolean alreadyThere = best == departure.getEpochSecond() && destinations.stream().anyMatch(origins::contains);
        for (int rides = 1; rides <= MAX_RIDES && !alreadyThere; rides++) {
            Map<String, Long> readyNext = new HashMap<>(ready);
            long bestThisRound = best;
            for (List<Stop> train : trains) {
                if (train.isEmpty() || train.get(0).departure() > latestFirstDeparture) {
                    continue;
                }
                boolean onBoard = false;
                for (Stop stop : train) {
                    if (onBoard) {
                        bestThisRound = Math.min(bestThisRound, arriveAt(stop, destinations, readyNext));
                    }
                    if (ready.getOrDefault(stop.stationId(), NEVER) <= stop.departure()) {
                        onBoard = true;
                    }
                    if (stop.closedAhead()) {
                        onBoard = false;
                    }
                }
            }
            if (bestThisRound < best) {
                best = bestThisRound;
                answers.add(new Answer(rides, best));
            }
            ready = readyNext;
        }
        return answers;
    }

    private long arriveAt(Stop stop, Set<String> destinations, Map<String, Long> ready) {
        long change = changeSeconds.getOrDefault(stop.stationId(), 0);
        ready.merge(stop.stationId(), stop.arrival() + change, Math::min);
        walkFrom(stop.stationId(), stop.arrival(), ready);
        long reached = NEVER;
        if (destinations.contains(stop.stationId())) {
            reached = stop.arrival();
        }
        for (Map.Entry<String, Integer> walk : walkSeconds.getOrDefault(stop.stationId(), Map.of()).entrySet()) {
            if (destinations.contains(walk.getKey())) {
                reached = Math.min(reached, stop.arrival() + walk.getValue());
            }
        }
        return reached;
    }

    private void walkFrom(String stationId, long time, Map<String, Long> ready) {
        for (Map.Entry<String, Integer> walk : walkSeconds.getOrDefault(stationId, Map.of()).entrySet()) {
            ready.merge(walk.getKey(), time + walk.getValue(), Math::min);
        }
    }

    /** Whether leaving at this moment still arrives by then with at most this many trains. */
    boolean canStillMakeIt(Set<String> origins, Set<String> destinations, Instant leaving, long latestFirstDeparture, Answer wanted) {
        for (Answer answer : plan(origins, destinations, leaving, latestFirstDeparture)) {
            if (answer.rides() <= wanted.rides() && answer.arrival() <= wanted.arrival()) {
                return true;
            }
        }
        return false;
    }

    int walkSecondsBetween(String from, String to) {
        return walkSeconds.getOrDefault(from, Map.of()).getOrDefault(to, Integer.MAX_VALUE);
    }

    int changeSecondsAt(String stationId) {
        return changeSeconds.getOrDefault(stationId, 0);
    }
}
