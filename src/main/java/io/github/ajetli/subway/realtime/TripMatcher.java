package io.github.ajetli.subway.realtime;

import io.github.ajetli.subway.schedule.Direction;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ServiceTime;
import io.github.ajetli.subway.schedule.StopTime;
import io.github.ajetli.subway.schedule.Trip;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Finds the schedule trip a live train is running, so its live times can replace the scheduled ones.
 * Live IDs are the end of schedule IDs: live "066400_G..N14R" is schedule "AFA26GEN-1038-Weekday-00_066400_G..N14R".
 * Build a new matcher whenever the schedule changes.
 */
public class TripMatcher {

    /** 24 hours, in the hundredths of a minute that trip IDs count in. */
    private static final int ONE_DAY_IN_START_CODE_UNITS = 24 * 60 * 100;

    // Live and scheduled times further apart than this can't be the same train, however late it runs.
    // It's far above any real delay and far below 24 hours, the mix-up it's there to catch.
    private static final Duration IMPOSSIBLE_GAP = Duration.ofHours(6);

    // The 9 trains first matched this way were at most 11 minutes off. Later than 30 is more likely another train.
    private static final Duration SECOND_STOP_MAX_GAP = Duration.ofMinutes(30);

    private final Schedule schedule;
    private final Map<String, List<Trip>> tripsByLiveStyleId = new HashMap<>();
    private final Map<String, List<Trip>> tripsByStartRouteDirection = new HashMap<>();
    private final Map<String, List<Trip>> tripsBySecondStopRouteDirection = new HashMap<>();

    public TripMatcher(Schedule schedule) {
        this.schedule = schedule;
        for (Trip trip : schedule.trips()) {
            addToIndexes(trip);
        }
    }

    public Schedule schedule() {
        return schedule;
    }

    /**
     * Matches every live train, in the order given. Use this over match() when all the trains are at hand:
     * two trains that share an ID can only be told apart by looking at both.
     */
    public List<MatchedTrain> matchAll(List<LiveTrip> liveTrips) {
        Map<String, List<LiveTrip>> trainsById = new HashMap<>();
        for (LiveTrip liveTrip : liveTrips) {
            String key = liveTrainGroupKey(liveTrip);
            List<LiveTrip> sameId = trainsById.get(key);
            if (sameId == null) {
                sameId = new ArrayList<>();
                trainsById.put(key, sameId);
            }
            sameId.add(liveTrip);
        }
        List<MatchedTrain> matched = new ArrayList<>();
        for (LiveTrip liveTrip : liveTrips) {
            List<LiveTrip> sameId = trainsById.get(liveTrainGroupKey(liveTrip));
            matched.add(new MatchedTrain(liveTrip, match(liveTrip, sameId)));
        }
        return removeConflictingMatches(matched);
    }

    private static String liveTrainGroupKey(LiveTrip liveTrip) {
        return liveTrip.routeId() + " " + liveTrip.tripId() + " " + liveTrip.startDate();
    }

    private static List<MatchedTrain> removeConflictingMatches(List<MatchedTrain> matched) {
        Map<String, Integer> claimsByRun = new HashMap<>();
        for (MatchedTrain train : matched) {
            if (train.match().isPresent()) {
                String key = train.liveTrip().startDate() + " " + train.match().get().scheduledTrip().tripId();
                claimsByRun.merge(key, 1, Integer::sum);
            }
        }
        List<MatchedTrain> uniqueMatches = new ArrayList<>();
        for (MatchedTrain train : matched) {
            if (train.match().isPresent()) {
                String key = train.liveTrip().startDate() + " " + train.match().get().scheduledTrip().tripId();
                if (claimsByRun.get(key) > 1) {
                    uniqueMatches.add(new MatchedTrain(train.liveTrip(), Optional.empty()));
                    continue;
                }
            }
            uniqueMatches.add(train);
        }
        return uniqueMatches;
    }

    /** Empty when no trip running that day fits, or when several different trips do. */
    public Optional<TripMatch> match(LiveTrip liveTrip) {
        return match(liveTrip, List.of(liveTrip));
    }

    private Optional<TripMatch> match(LiveTrip liveTrip, List<LiveTrip> trainsWithThisId) {
        List<String> idsToTry = idsToTry(liveTrip.tripId());

        for (String liveId : idsToTry) {
            Optional<Trip> trip = matchById(liveId, liveTrip.startDate());
            if (trip.isPresent() && couldBeTheSameTrain(liveTrip, trip.get())) {
                return Optional.of(new TripMatch(trip.get(), MatchMethod.EXACT_ID));
            }
        }
        for (String liveId : idsToTry) {
            Optional<Trip> trip = matchByStartRouteDirection(liveId, liveTrip, trainsWithThisId);
            if (trip.isPresent() && couldBeTheSameTrain(liveTrip, trip.get())) {
                return Optional.of(new TripMatch(trip.get(), MatchMethod.START_TIME_ROUTE_DIRECTION));
            }
        }
        for (String liveId : idsToTry) {
            Optional<Trip> bySecondStop = matchBySecondStop(liveId, liveTrip);
            if (bySecondStop.isPresent()) {
                return Optional.of(new TripMatch(bySecondStop.get(), MatchMethod.SECOND_STOP_TIME_ROUTE_DIRECTION));
            }
        }
        return Optional.empty();
    }

    /**
     * The live ID as written, then, if its start time is past 24 hours, the same ID 24 hours earlier.
     * Late at night some live IDs come 24 hours ahead: live "282450_1..S15R" (47:04) is the train
     * the schedule calls "138450_1..S15R" (23:04). The schedule itself also has real starts past 24 hours,
     * for trips after midnight, so the ID as written is tried first.
     */
    private static List<String> idsToTry(String liveTripId) {
        List<String> ids = new ArrayList<>();
        ids.add(liveTripId);

        Optional<MtaTripId> parsedId = MtaTripId.parse(liveTripId);
        if (parsedId.isEmpty()) {
            return ids;
        }
        int startCode = Integer.parseInt(parsedId.get().startCode());
        if (startCode >= ONE_DAY_IN_START_CODE_UNITS) {
            String dayEarlierStartCode = String.format("%06d", startCode - ONE_DAY_IN_START_CODE_UNITS);
            String restOfId = liveTripId.substring(parsedId.get().startCode().length());
            ids.add(dayEarlierStartCode + restOfId);
        }
        return ids;
    }

    private boolean couldBeTheSameTrain(LiveTrip liveTrip, Trip scheduledTrip) {
        return isWithin(IMPOSSIBLE_GAP, liveTrip, scheduledTrip);
    }

    /** Whether the live and scheduled times at the first stop both list are less than this far apart. */
    private boolean isWithin(Duration maxGap, LiveTrip liveTrip, Trip scheduledTrip) {
        List<StopTime> scheduledStops = schedule.stopTimesForTrip(scheduledTrip.tripId());
        for (LiveStopTime liveStop : liveTrip.upcomingStops()) {
            for (StopTime scheduledStop : scheduledStops) {
                if (scheduledStop.stopId().equals(liveStop.stopId()) && liveStop.bestTime() != null) {
                    Instant scheduledTime = ServiceTime.toInstant(
                            liveTrip.startDate(), scheduledStop.arrivalSecondsAfterMidnight());
                    Duration gap = Duration.between(scheduledTime, liveStop.bestTime()).abs();
                    return gap.compareTo(maxGap) < 0;
                }
            }
        }
        // No stop in common to compare, so the ID is all there is to go on.
        return true;
    }

    private Optional<Trip> matchById(String liveId, LocalDate startDate) {
        List<Trip> candidates = tripsRunningOn(tripsByLiveStyleId.get(withTwoDots(liveId)), startDate);
        return pickOne(candidates);
    }

    private Optional<Trip> matchByStartRouteDirection(String liveId, LiveTrip liveTrip, List<LiveTrip> trainsWithThisId) {
        Optional<MtaTripId> parsedId = MtaTripId.parse(liveId);
        if (parsedId.isEmpty()) {
            return Optional.empty();
        }
        // A path code the schedule doesn't have means the train runs a path it wasn't scheduled for,
        // so no schedule trip describes it.
        if (parsedId.get().hasPathCode()) {
            return Optional.empty();
        }
        String key = startRouteDirectionKey(parsedId.get().startCode(), liveTrip.routeId(), parsedId.get().direction());
        List<Trip> candidates = tripsRunningOn(tripsByStartRouteDirection.get(key), liveTrip.startDate());
        Optional<Trip> onlyOne = pickOne(candidates);
        if (onlyOne.isPresent()) {
            return onlyOne;
        }
        return pickBetween(candidates, liveTrip, trainsWithThisId);
    }

    /**
     * Several different trips share this start, line and direction. Two 7s leave at 6:34:30, one from Main St and
     * one from 111 St. Trips the train can't be, because they skip one of its stops, go first. If more than one
     * is left, reserve each train's sole remaining trip before pairing unresolved trains in running order.
     * Trains on one track can't pass each other, so the order holds even when one is late.
     */
    private Optional<Trip> pickBetween(List<Trip> candidates, LiveTrip liveTrip, List<LiveTrip> trainsWithThisId) {
        List<Trip> distinctCandidates = distinctTrips(candidates);
        List<List<Trip>> possibleByTrain = new ArrayList<>();
        for (LiveTrip train : trainsWithThisId) {
            possibleByTrain.add(possibleTrips(distinctCandidates, train));
        }
        removeClaimedTrips(possibleByTrain);
        List<Trip> possible = possibleByTrain.get(trainsWithThisId.indexOf(liveTrip));
        if (possible.size() == 1) {
            return Optional.of(possible.get(0));
        }
        if (possible.isEmpty()) {
            return Optional.empty();
        }
        Optional<Trip> paired = pairUnresolvedTrains(possibleByTrain, trainsWithThisId, liveTrip);
        if (paired.isPresent() && possible.contains(paired.get())) {
            return paired;
        }
        return Optional.empty();
    }

    private List<Trip> distinctTrips(List<Trip> candidates) {
        List<Trip> ordered = new ArrayList<>(candidates);
        ordered.sort(Comparator.comparing(Trip::tripId));
        List<Trip> distinct = new ArrayList<>();
        for (Trip candidate : ordered) {
            List<StopTime> candidateStops = schedule.stopTimesForTrip(candidate.tripId());
            boolean duplicate = false;
            for (Trip trip : distinct) {
                if (sameStopsAndTimes(candidateStops, schedule.stopTimesForTrip(trip.tripId()))) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) {
                distinct.add(candidate);
            }
        }
        return distinct;
    }

    private Optional<Trip> pairUnresolvedTrains(List<List<Trip>> possibleByTrain,
            List<LiveTrip> trainsWithThisId, LiveTrip liveTrip) {
        List<LiveTrip> unresolvedTrains = new ArrayList<>();
        List<Trip> unresolvedTrips = new ArrayList<>();
        for (int index = 0; index < trainsWithThisId.size(); index++) {
            List<Trip> possible = possibleByTrain.get(index);
            if (possible.size() > 1) {
                unresolvedTrains.add(trainsWithThisId.get(index));
                for (Trip trip : possible) {
                    if (!unresolvedTrips.contains(trip)) {
                        unresolvedTrips.add(trip);
                    }
                }
            }
        }
        if (unresolvedTrips.size() != unresolvedTrains.size()) {
            return Optional.empty();
        }
        return pairInOrder(unresolvedTrips, liveTrip, unresolvedTrains);
    }

    private List<Trip> possibleTrips(List<Trip> candidates, LiveTrip train) {
        List<Trip> possible = new ArrayList<>();
        for (Trip candidate : candidates) {
            if (servesEveryUpcomingStop(candidate, train) && couldBeTheSameTrain(train, candidate)) {
                possible.add(candidate);
            }
        }
        return possible;
    }

    private static void removeClaimedTrips(List<List<Trip>> possibleByTrain) {
        boolean changed = true;
        while (changed) {
            changed = false;
            List<Trip> claimed = new ArrayList<>();
            for (List<Trip> possible : possibleByTrain) {
                if (possible.size() == 1) {
                    claimed.add(possible.get(0));
                }
            }
            for (List<Trip> possible : possibleByTrain) {
                if (possible.size() > 1 && possible.removeAll(claimed)) {
                    changed = true;
                }
            }
        }
    }

    private Optional<Trip> pairInOrder(List<Trip> candidates, LiveTrip liveTrip, List<LiveTrip> trainsWithThisId) {
        Optional<String> sharedStopId = stopServedByAll(candidates, trainsWithThisId);
        if (sharedStopId.isEmpty()) {
            return Optional.empty();
        }
        String stopId = sharedStopId.get();
        List<Trip> tripsInOrder = new ArrayList<>(candidates);
        tripsInOrder.sort(Comparator.comparingInt(trip -> scheduledSecondsAt(trip, stopId)));
        List<LiveTrip> trainsInOrder = new ArrayList<>(trainsWithThisId);
        trainsInOrder.sort(Comparator.comparing(train -> liveTimeAt(train, stopId)));
        for (int index = 0; index < trainsInOrder.size(); index++) {
            if (trainsInOrder.get(index) == liveTrip) {
                return Optional.of(tripsInOrder.get(index));
            }
        }
        return Optional.empty();
    }

    private Optional<String> stopServedByAll(List<Trip> trips, List<LiveTrip> trains) {
        for (LiveStopTime stop : trains.get(0).upcomingStops()) {
            boolean servedByAll = true;
            for (Trip trip : trips) {
                servedByAll = servedByAll && scheduledSecondsAt(trip, stop.stopId()) >= 0;
            }
            for (LiveTrip train : trains) {
                servedByAll = servedByAll && liveTimeAt(train, stop.stopId()) != null;
            }
            if (servedByAll) {
                return Optional.of(stop.stopId());
            }
        }
        return Optional.empty();
    }

    /** -1 if the trip doesn't stop there. */
    private int scheduledSecondsAt(Trip trip, String stopId) {
        for (StopTime stopTime : schedule.stopTimesForTrip(trip.tripId())) {
            if (stopTime.stopId().equals(stopId)) {
                return stopTime.arrivalSecondsAfterMidnight();
            }
        }
        return -1;
    }

    /** Null if the train doesn't stop there, or the feed gives no time. */
    private static Instant liveTimeAt(LiveTrip train, String stopId) {
        for (LiveStopTime stop : train.upcomingStops()) {
            if (stop.stopId().equals(stopId)) {
                return stop.bestTime();
            }
        }
        return null;
    }

    private boolean servesEveryUpcomingStop(Trip trip, LiveTrip liveTrip) {
        for (LiveStopTime stop : liveTrip.upcomingStops()) {
            if (scheduledSecondsAt(trip, stop.stopId()) < 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * Some southbound D trains carry the time they leave Bedford Park Blvd, their second stop, where the schedule's
     * ID uses Norwood-205 St, the first. This is the loosest match, so the train must also fit the trip's stops
     * and be close to its times. A train with no stops left can't be checked, so it isn't matched this way.
     */
    private Optional<Trip> matchBySecondStop(String liveId, LiveTrip liveTrip) {
        Optional<MtaTripId> parsedId = MtaTripId.parse(liveId);
        if (parsedId.isEmpty() || parsedId.get().hasPathCode() || liveTrip.upcomingStops().isEmpty()) {
            return Optional.empty();
        }
        String key = startRouteDirectionKey(parsedId.get().startCode(), liveTrip.routeId(), parsedId.get().direction());
        Optional<Trip> trip = pickOne(tripsRunningOn(tripsBySecondStopRouteDirection.get(key), liveTrip.startDate()));
        if (trip.isEmpty() || !servesEveryUpcomingStop(trip.get(), liveTrip)) {
            return Optional.empty();
        }
        if (!isWithin(SECOND_STOP_MAX_GAP, liveTrip, trip.get())) {
            return Optional.empty();
        }
        return trip;
    }

    /**
     * One candidate is a match. Several are a match only when they stop at the same stops at the same times:
     * the schedule sometimes lists one train twice under two serviceIds that both run that day.
     * Then the smallest tripId wins, so the same train always gets the same answer.
     */
    private Optional<Trip> pickOne(List<Trip> candidates) {
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        Trip chosen = candidates.get(0);
        List<StopTime> chosenStopTimes = schedule.stopTimesForTrip(chosen.tripId());
        for (Trip candidate : candidates) {
            List<StopTime> candidateStopTimes = schedule.stopTimesForTrip(candidate.tripId());
            if (!sameStopsAndTimes(candidateStopTimes, chosenStopTimes)) {
                return Optional.empty();
            }
            if (candidate.tripId().compareTo(chosen.tripId()) < 0) {
                chosen = candidate;
            }
        }
        return Optional.of(chosen);
    }

    // Compares everything but the tripId, which always differs between two copies of one train.
    private static boolean sameStopsAndTimes(List<StopTime> first, List<StopTime> second) {
        if (first.size() != second.size()) {
            return false;
        }
        for (int index = 0; index < first.size(); index++) {
            StopTime a = first.get(index);
            StopTime b = second.get(index);
            boolean same = a.stopId().equals(b.stopId())
                    && a.arrivalSecondsAfterMidnight() == b.arrivalSecondsAfterMidnight()
                    && a.departureSecondsAfterMidnight() == b.departureSecondsAfterMidnight();
            if (!same) {
                return false;
            }
        }
        return true;
    }

    private List<Trip> tripsRunningOn(List<Trip> trips, LocalDate date) {
        List<Trip> running = new ArrayList<>();
        if (trips == null) {
            return running;
        }
        for (Trip trip : trips) {
            if (schedule.runsOn(trip.serviceId(), date)) {
                running.add(trip);
            }
        }
        return running;
    }

    private void addToIndexes(Trip trip) {
        String liveStyleId = liveStyleId(trip.tripId());
        addToGroup(tripsByLiveStyleId, withTwoDots(liveStyleId), trip);

        Optional<MtaTripId> parsedId = MtaTripId.parse(liveStyleId);
        if (parsedId.isPresent()) {
            String key = startRouteDirectionKey(parsedId.get().startCode(), trip.routeId(), trip.direction());
            addToGroup(tripsByStartRouteDirection, key, trip);
        }
        List<StopTime> stops = schedule.stopTimesForTrip(trip.tripId());
        if (stops.size() > 2) {
            // Trip IDs count in hundredths of a minute.
            String secondStopCode = String.format("%06d", stops.get(1).departureSecondsAfterMidnight() * 100 / 60);
            addToGroup(tripsBySecondStopRouteDirection, startRouteDirectionKey(secondStopCode, trip.routeId(), trip.direction()), trip);
        }
    }

    /** The part of a schedule trip ID after its first "_", which is the form live feeds use. */
    private static String liveStyleId(String scheduleTripId) {
        int firstUnderscore = scheduleTripId.indexOf('_');
        return scheduleTripId.substring(firstUnderscore + 1);
    }

    /** MTA writes some trips with one dot in one place and two in the other: live "SI.N03R" is scheduled "SI..N03R". */
    private static String withTwoDots(String tripId) {
        if (tripId.contains("..")) {
            return tripId;
        }
        return tripId.replace(".", "..");
    }

    private static String startRouteDirectionKey(String startCode, String routeId, Direction direction) {
        return startCode + " " + routeId + " " + direction;
    }

    private static void addToGroup(Map<String, List<Trip>> groups, String key, Trip trip) {
        List<Trip> group = groups.get(key);
        if (group == null) {
            group = new ArrayList<>();
            groups.put(key, group);
        }
        group.add(trip);
    }
}
