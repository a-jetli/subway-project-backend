package io.github.ajetli.subway.routing;

import io.github.ajetli.subway.routing.Timetable.Run;
import io.github.ajetli.subway.routing.TransitNetwork.PatternStop;
import io.github.ajetli.subway.routing.TransitNetwork.Walk;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Time-dependent Dijkstra over stations.
 *
 * Plain Dijkstra keeps a running total for every station and always settles the unsettled station with the
 * smallest total next. Here the total is a clock time: when the rider can be ready to board at that station.
 * An arrow from station A is "board the next train of some line at A and ride it to a later stop B". Its cost
 * isn't fixed: it's the wait for that next train plus the ride, so it depends on when the rider reaches A.
 * Riding through stations without changing costs nothing extra; only changing trains adds change or walk time.
 *
 * It returns one journey: the earliest arrival. It doesn't care how many transfers that takes.
 */
public class DijkstraPlanner {

    private final TransitNetwork network;
    private final JourneyBuilder journeyBuilder;

    public DijkstraPlanner(TransitNetwork network) {
        this.network = network;
        this.journeyBuilder = new JourneyBuilder(network.schedule());
    }

    public Optional<Journey> plan(Timetable timetable, Set<String> originStationIds, Set<String> destinationStationIds,
                                  Instant askedFor) {
        Instant departure = Timetable.roundUpToWholeSecond(askedFor);
        Map<String, Label> bestReady = new HashMap<>();
        Set<String> settled = new HashSet<>();
        // The queue always hands back the label with the earliest time: Dijkstra's "smallest total next".
        PriorityQueue<Label> queue = new PriorityQueue<>(Comparator.comparingLong(Label::time));
        Label bestAtDestination = null;

        for (String stationId : originStationIds) {
            Label start = Label.start(stationId, departure.getEpochSecond());
            bestReady.put(stationId, start);
            queue.add(start);
            if (destinationStationIds.contains(stationId)) {
                bestAtDestination = start;
            }
        }

        while (!queue.isEmpty()) {
            Label ready = queue.poll();
            // Being ready to board can't come before arriving, so once the queue passes the best arrival
            // at the destination, nothing left can beat it.
            if (bestAtDestination != null && ready.time() >= bestAtDestination.time()) {
                break;
            }
            if (!settled.add(ready.stationId())) {
                continue;
            }
            for (Label arrival : arrivalsFrom(ready, timetable)) {
                bestAtDestination = keepEarlierAtDestination(arrival, bestAtDestination, destinationStationIds);
                for (Label nextReady : readyLabelsAfter(arrival)) {
                    bestAtDestination = keepEarlierAtDestination(nextReady, bestAtDestination, destinationStationIds);
                    Label known = bestReady.get(nextReady.stationId());
                    if (known == null || nextReady.time() < known.time()) {
                        bestReady.put(nextReady.stationId(), nextReady);
                        queue.add(nextReady);
                    }
                }
            }
            if (ready.kind() == Label.Kind.START) {
                for (Label walked : walksFrom(ready)) {
                    bestAtDestination = keepEarlierAtDestination(walked, bestAtDestination, destinationStationIds);
                    Label known = bestReady.get(walked.stationId());
                    if (known == null || walked.time() < known.time()) {
                        bestReady.put(walked.stationId(), walked);
                        queue.add(walked);
                    }
                }
            }
        }

        if (bestAtDestination == null) {
            return Optional.empty();
        }
        return Optional.of(journeyBuilder.build(bestAtDestination, departure));
    }

    /** Every arrow out of a station: for each line through it, the next train, ridden to each later stop. */
    private List<Label> arrivalsFrom(Label ready, Timetable timetable) {
        List<Label> arrivals = new ArrayList<>();
        for (PatternStop patternStop : network.patternStopsAt(ready.stationId())) {
            Pattern pattern = patternStop.pattern();
            int boardIndex = patternStop.index();
            for (RunGroup runGroup : timetable.runGroups(pattern)) {
                Run run = runGroup.firstLeaving(boardIndex, ready.time());
                if (run == null) {
                    continue;
                }
                for (int index = boardIndex + 1; index < pattern.stationIds().size(); index++) {
                    if (runGroup.isClosedInto(index)) {
                        break;
                    }
                    String stationId = pattern.stationIds().get(index);
                    arrivals.add(Label.ride(stationId, run.arrivals()[index], ready, run, boardIndex, index));
                }
            }
        }
        return arrivals;
    }

    /** After riding into a station: change platforms there, or walk to a neighboring station. */
    private List<Label> readyLabelsAfter(Label rideArrival) {
        List<Label> readyLabels = new ArrayList<>();
        int changeSeconds = network.changeSecondsAt(rideArrival.stationId());
        readyLabels.add(Label.change(rideArrival.stationId(), rideArrival.time() + changeSeconds, rideArrival));
        readyLabels.addAll(walksFrom(rideArrival));
        return readyLabels;
    }

    private List<Label> walksFrom(Label arrival) {
        List<Label> walked = new ArrayList<>();
        for (Walk walk : network.walksFrom(arrival.stationId())) {
            walked.add(Label.walk(walk.toStationId(), arrival.time() + walk.seconds(), arrival));
        }
        return walked;
    }

    // A CHANGE label is "ready to board", not an arrival, so only rides and walks count as reaching the destination.
    private static Label keepEarlierAtDestination(Label arrival, Label best, Set<String> destinationStationIds) {
        if (arrival.kind() == Label.Kind.CHANGE || !destinationStationIds.contains(arrival.stationId())) {
            return best;
        }
        if (best == null || arrival.time() < best.time()) {
            return arrival;
        }
        return best;
    }
}
