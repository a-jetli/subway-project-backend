package io.github.ajetli.subway.routing;

import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.StationComplex;
import io.github.ajetli.subway.schedule.StopTime;
import io.github.ajetli.subway.schedule.Transfer;
import io.github.ajetli.subway.schedule.Trip;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The parts of a Schedule the trip planner needs, arranged for searching. Built once per schedule.
 *
 * Trips that stop at exactly the same stations in the same order share a Pattern. The 1 train has a
 * handful of patterns (full run, short turns, each direction) shared by thousands of trips, so a planner
 * looks at "the 1 local, southbound" once instead of at every trip separately.
 *
 * The planner works with stations, not platforms: arriving on 127S and leaving from 127N are both "station 127".
 */
public class TransitNetwork {

    /** Where a station sits in a pattern: pattern.stationIds().get(index) is the station. */
    public record PatternStop(Pattern pattern, int index) {
    }

    /** A walk from one station to another, like Times Sq 1 2 3 to Times Sq 7. */
    public record Walk(String toStationId, int seconds) {
    }

    // MTA's transfers.txt has no row between South Ferry (1) and Whitehall St (R W), although they're one
    // station with a free transfer. 300 is the longest walk MTA lists inside Times Sq, so it's a careful guess.
    private static final int UNLISTED_WALK_SECONDS = 300;

    private final Schedule schedule;
    private final List<Pattern> patterns = new ArrayList<>();
    private final Map<String, List<PatternStop>> patternStopsByStationId = new HashMap<>();
    private final Map<String, List<Walk>> walksByStationId = new HashMap<>();
    // Seconds to change trains without leaving a station. MTA's transfers.txt lists most stations with
    // themselves as both ends; a station it doesn't list counts as 0.
    private final Map<String, Integer> changeSecondsByStationId = new HashMap<>();

    public TransitNetwork(Schedule schedule) {
        this.schedule = schedule;
        groupTripsIntoPatterns();
        indexPatternsByStation();
        readTransfers();
        addUnlistedWalksInsideComplexes();
        addWalksThatChainOtherWalks();
    }

    private void groupTripsIntoPatterns() {
        // Sorted by station sequence, so the same schedule always gives the same order and the same answers.
        Map<String, List<Trip>> tripsByStationSequence = new TreeMap<>();
        for (Trip trip : schedule.trips()) {
            List<String> stationIds = stationSequence(trip);
            if (stationIds.size() < 2) {
                // A trip needs two stops to take anyone anywhere.
                continue;
            }
            String sequence = String.join(" ", stationIds);
            List<Trip> trips = tripsByStationSequence.get(sequence);
            if (trips == null) {
                trips = new ArrayList<>();
                tripsByStationSequence.put(sequence, trips);
            }
            trips.add(trip);
        }
        for (List<Trip> trips : tripsByStationSequence.values()) {
            patterns.add(new Pattern(stationSequence(trips.get(0)), trips));
        }
    }

    private List<String> stationSequence(Trip trip) {
        List<String> stationIds = new ArrayList<>();
        for (StopTime stopTime : schedule.stopTimesForTrip(trip.tripId())) {
            stationIds.add(schedule.stationIdOf(stopTime.stopId()));
        }
        return stationIds;
    }

    private void indexPatternsByStation() {
        for (Pattern pattern : patterns) {
            for (int index = 0; index < pattern.stationIds().size(); index++) {
                String stationId = pattern.stationIds().get(index);
                List<PatternStop> patternStops = patternStopsByStationId.get(stationId);
                if (patternStops == null) {
                    patternStops = new ArrayList<>();
                    patternStopsByStationId.put(stationId, patternStops);
                }
                patternStops.add(new PatternStop(pattern, index));
            }
        }
    }

    private void readTransfers() {
        for (Transfer transfer : schedule.transfers()) {
            String fromStationId = schedule.stationIdOf(transfer.fromStopId());
            String toStationId = schedule.stationIdOf(transfer.toStopId());
            if (fromStationId.equals(toStationId)) {
                changeSecondsByStationId.put(fromStationId, transfer.minTransferSeconds());
                continue;
            }
            // MTA can list one walk twice, once between stations and once between their platforms.
            keepShorterWalk(fromStationId, toStationId, transfer.minTransferSeconds());
        }
    }

    private void addUnlistedWalksInsideComplexes() {
        for (StationComplex complex : schedule.complexes()) {
            for (String fromStationId : complex.stationIds()) {
                for (String toStationId : complex.stationIds()) {
                    if (!fromStationId.equals(toStationId) && !hasWalk(fromStationId, toStationId)) {
                        keepShorterWalk(fromStationId, toStationId, UNLISTED_WALK_SECONDS);
                    }
                }
            }
        }
    }

    /**
     * The planner takes at most one walk between trains, so walking A to B and then B to C has to be listed
     * as its own walk from A to C. Keeps going until no pair of walks gives a new or shorter one.
     */
    private void addWalksThatChainOtherWalks() {
        boolean foundShorterWalk = true;
        while (foundShorterWalk) {
            foundShorterWalk = false;
            for (String fromStationId : new ArrayList<>(walksByStationId.keySet())) {
                for (Walk firstWalk : new ArrayList<>(walksFrom(fromStationId))) {
                    for (Walk secondWalk : walksFrom(firstWalk.toStationId())) {
                        String toStationId = secondWalk.toStationId();
                        if (toStationId.equals(fromStationId)) {
                            continue;
                        }
                        int seconds = firstWalk.seconds() + secondWalk.seconds();
                        if (keepShorterWalk(fromStationId, toStationId, seconds)) {
                            foundShorterWalk = true;
                        }
                    }
                }
            }
        }
    }

    /** Adds the walk, or shortens the one already listed. Returns whether anything changed. */
    private boolean keepShorterWalk(String fromStationId, String toStationId, int seconds) {
        List<Walk> walks = walksByStationId.get(fromStationId);
        if (walks == null) {
            walks = new ArrayList<>();
            walksByStationId.put(fromStationId, walks);
        }
        for (int index = 0; index < walks.size(); index++) {
            Walk listed = walks.get(index);
            if (!listed.toStationId().equals(toStationId)) {
                continue;
            }
            if (seconds >= listed.seconds()) {
                return false;
            }
            walks.set(index, new Walk(toStationId, seconds));
            return true;
        }
        walks.add(new Walk(toStationId, seconds));
        return true;
    }

    private boolean hasWalk(String fromStationId, String toStationId) {
        for (Walk walk : walksFrom(fromStationId)) {
            if (walk.toStationId().equals(toStationId)) {
                return true;
            }
        }
        return false;
    }

    public Schedule schedule() {
        return schedule;
    }

    public List<Pattern> patterns() {
        return Collections.unmodifiableList(patterns);
    }

    /** Every pattern that stops at the station, and where. Empty for a station no trip uses. */
    public List<PatternStop> patternStopsAt(String stationId) {
        List<PatternStop> patternStops = patternStopsByStationId.get(stationId);
        if (patternStops == null) {
            return List.of();
        }
        return Collections.unmodifiableList(patternStops);
    }

    /** Walks to other stations. Changing trains within the same station is changeSecondsAt instead. */
    public List<Walk> walksFrom(String stationId) {
        List<Walk> walks = walksByStationId.get(stationId);
        if (walks == null) {
            return List.of();
        }
        return Collections.unmodifiableList(walks);
    }

    public int changeSecondsAt(String stationId) {
        return changeSecondsByStationId.getOrDefault(stationId, 0);
    }
}
