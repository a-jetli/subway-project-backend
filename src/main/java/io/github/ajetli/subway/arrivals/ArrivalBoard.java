package io.github.ajetli.subway.arrivals;

import io.github.ajetli.subway.realtime.LiveStopTime;
import io.github.ajetli.subway.realtime.LiveTrip;
import io.github.ajetli.subway.realtime.MatchedTrain;
import io.github.ajetli.subway.realtime.TripMatch;
import io.github.ajetli.subway.realtime.TripMatcher;
import io.github.ajetli.subway.schedule.Direction;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ServiceTime;
import io.github.ajetli.subway.schedule.ServiceTime.ServiceDay;
import io.github.ajetli.subway.schedule.StationComplex;
import io.github.ajetli.subway.schedule.Stop;
import io.github.ajetli.subway.schedule.StopTime;
import io.github.ajetli.subway.schedule.Trip;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Lists the trains due at a station, with live times laid over the schedule.
 * A live train replaces its scheduled trip. Scheduled trips with no live train show their timetable time.
 * Live trains with no schedule match show with their live time only. A train isn't listed where it ends.
 * Build a new board whenever the schedule changes, with a TripMatcher built from that same schedule.
 */
public class ArrivalBoard {

    private final Schedule schedule;
    private final TripMatcher tripMatcher;

    public ArrivalBoard(Schedule schedule, TripMatcher tripMatcher) {
        this.schedule = schedule;
        this.tripMatcher = tripMatcher;
    }

    public Schedule schedule() {
        return schedule;
    }

    /**
     * Trains due at every platform of a station complex from {@code from} until {@code from + lookahead},
     * soonest first. An unknown complex has no platforms, so it gets an empty list.
     */
    public List<Arrival> arrivalsAt(String complexId, List<LiveTrip> liveTrips, Instant from, Duration lookahead) {
        Set<String> platformIds = platformIdsAt(complexId);
        Instant until = from.plus(lookahead);
        List<Arrival> arrivals = new ArrayList<>();
        // Scheduled stops that a live train already covers, so they aren't listed twice.
        Set<String> coveredVisits = new HashSet<>();

        for (MatchedTrain matchedTrain : tripMatcher.matchAll(liveTrips)) {
            LiveTrip liveTrip = matchedTrain.liveTrip();
            Optional<TripMatch> match = matchedTrain.match();
            if (match.isPresent()) {
                coverScheduledVisits(match.get().scheduledTrip(), liveTrip.startDate(), platformIds, coveredVisits);
            }
            addLiveArrivals(arrivals, liveTrip, match, platformIds, from, until);
        }
        addScheduledArrivals(arrivals, platformIds, coveredVisits, from, until);

        arrivals.sort(Comparator.comparing(Arrival::time));
        return arrivals;
    }

    private Set<String> platformIdsAt(String complexId) {
        Set<String> platformIds = new HashSet<>();
        Optional<StationComplex> complex = schedule.findComplex(complexId);
        if (complex.isEmpty()) {
            return platformIds;
        }
        for (String stationId : complex.get().stationIds()) {
            for (Stop platform : schedule.platformsAt(stationId)) {
                platformIds.add(platform.stopId());
            }
        }
        return platformIds;
    }

    private void addLiveArrivals(
            List<Arrival> arrivals, LiveTrip liveTrip, Optional<TripMatch> match,
            Set<String> platformIds, Instant from, Instant until) {
        List<LiveStopTime> upcomingStops = liveTrip.upcomingStops();
        // Stops before the last one: nobody can board a train where it ends.
        for (int index = 0; index < upcomingStops.size() - 1; index++) {
            LiveStopTime liveStop = upcomingStops.get(index);
            if (!platformIds.contains(liveStop.stopId())) {
                continue;
            }
            Instant arrivalTime = liveStop.bestTime();
            if (arrivalTime == null) {
                continue;
            }
            // A train standing at the platform can still be boarded until its departure time.
            Instant leaveTime = leaveTimeOf(liveStop, arrivalTime);
            boolean alreadyLeft = leaveTime.isBefore(from);
            boolean afterWindow = !arrivalTime.isBefore(until);
            if (alreadyLeft || afterWindow) {
                continue;
            }
            arrivals.add(liveArrival(liveTrip, match, liveStop.stopId(), arrivalTime, leaveTime));
        }
    }

    private static Instant leaveTimeOf(LiveStopTime liveStop, Instant fallback) {
        if (liveStop.departureTime() != null) {
            return liveStop.departureTime();
        }
        return fallback;
    }

    private Arrival liveArrival(
            LiveTrip liveTrip, Optional<TripMatch> match, String platformId, Instant time, Instant departureTime) {
        TimeSource source = TimeSource.LIVE;
        if (!liveTrip.assigned()) {
            source = TimeSource.UNASSIGNED;
        }
        // Always read the end stop from the live trip: a rerouted train's feed is fresher than its timetable.
        String lastStationId = lastStationIdOf(liveTrip);
        if (match.isEmpty()) {
            Direction direction = Direction.ofPlatform(platformId);
            return new Arrival(liveTrip.routeId(), direction, labelFor(platformId, direction), lastStopName(liveTrip),
                    lastStationId, platformId, time, departureTime, source, liveTrip.tripId(), null);
        }
        Trip scheduledTrip = match.get().scheduledTrip();
        Long delaySeconds = delayAt(scheduledTrip, liveTrip.startDate(), platformId, time);
        return new Arrival(scheduledTrip.routeId(), scheduledTrip.direction(),
                labelFor(platformId, scheduledTrip.direction()), scheduledTrip.headsign(),
                lastStationId, platformId, time, departureTime, source, liveTrip.tripId(), delaySeconds);
    }

    private String labelFor(String platformId, Direction direction) {
        String stationId = schedule.stationIdOf(platformId);
        return schedule.directionLabel(stationId, direction).orElse(null);
    }

    /** Live time minus scheduled time at this platform, or null if the scheduled trip doesn't stop here. */
    private Long delayAt(Trip scheduledTrip, LocalDate serviceDate, String platformId, Instant liveTime) {
        for (StopTime stopTime : schedule.stopTimesForTrip(scheduledTrip.tripId())) {
            if (stopTime.stopId().equals(platformId)) {
                Instant scheduledTime = ServiceTime.toInstant(serviceDate, stopTime.arrivalSecondsAfterMidnight());
                return Duration.between(scheduledTime, liveTime).toSeconds();
            }
        }
        return null;
    }

    /** Parent station ID of the live trip's last stop, or null if the feed gives no known stop. */
    private String lastStationIdOf(LiveTrip liveTrip) {
        List<LiveStopTime> upcomingStops = liveTrip.upcomingStops();
        if (upcomingStops.isEmpty()) {
            return null;
        }
        String lastStopId = upcomingStops.get(upcomingStops.size() - 1).stopId();
        return knownStationIdOf(lastStopId);
    }

    /** Parent station ID of the timetable trip's last stop, or null if it has no known stop. */
    private String lastStationIdOf(String tripId) {
        List<StopTime> tripStops = schedule.stopTimesForTrip(tripId);
        if (tripStops.isEmpty()) {
            return null;
        }
        String lastStopId = tripStops.get(tripStops.size() - 1).stopId();
        return knownStationIdOf(lastStopId);
    }

    private String knownStationIdOf(String stopId) {
        if (stopId == null || schedule.findStop(stopId).isEmpty()) {
            return null;
        }
        return schedule.stationIdOf(stopId);
    }

    /** A live train with no schedule match has no headsign, so use the station at the end of its run. */
    private String lastStopName(LiveTrip liveTrip) {
        List<LiveStopTime> upcomingStops = liveTrip.upcomingStops();
        LiveStopTime lastStop = upcomingStops.get(upcomingStops.size() - 1);
        Optional<Stop> platform = schedule.findStop(lastStop.stopId());
        if (platform.isEmpty()) {
            return lastStop.stopId();
        }
        return platform.get().name();
    }

    private void coverScheduledVisits(
            Trip scheduledTrip, LocalDate serviceDate, Set<String> platformIds, Set<String> coveredVisits) {
        for (StopTime stopTime : schedule.stopTimesForTrip(scheduledTrip.tripId())) {
            if (!platformIds.contains(stopTime.stopId())) {
                continue;
            }
            Instant scheduledTime = ServiceTime.toInstant(serviceDate, stopTime.arrivalSecondsAfterMidnight());
            coveredVisits.add(visitKey(scheduledTrip.routeId(), stopTime.stopId(), scheduledTime));
        }
    }

    private void addScheduledArrivals(
            List<Arrival> arrivals, Set<String> platformIds, Set<String> coveredVisits, Instant from, Instant until) {
        LocalDate today = LocalDate.ofInstant(from, ServiceTime.NEW_YORK);
        // A trip from yesterday's service day can still be running after midnight (times past 24:00),
        // and the lookahead can reach into tomorrow's.
        List<ServiceDay> serviceDays = ServiceTime.serviceDaysBetween(today.minusDays(1), today.plusDays(1));

        for (String platformId : platformIds) {
            for (StopTime stopTime : schedule.stopTimesAtStop(platformId)) {
                for (ServiceDay serviceDay : serviceDays) {
                    addScheduledArrival(arrivals, stopTime, serviceDay, coveredVisits, from, until);
                }
            }
        }
    }

    private void addScheduledArrival(
            List<Arrival> arrivals, StopTime stopTime, ServiceDay serviceDay,
            Set<String> coveredVisits, Instant from, Instant until) {
        Instant arrivalTime = Instant.ofEpochSecond(serviceDay.start() + stopTime.arrivalSecondsAfterMidnight());
        Instant departureTime = Instant.ofEpochSecond(serviceDay.start() + stopTime.departureSecondsAfterMidnight());
        boolean alreadyLeft = departureTime.isBefore(from);
        boolean afterWindow = !arrivalTime.isBefore(until);
        if (alreadyLeft || afterWindow) {
            return;
        }
        if (isLastStop(stopTime)) {
            return;
        }
        Trip trip = schedule.findTrip(stopTime.tripId()).orElseThrow();
        if (!schedule.runsOn(trip.serviceId(), serviceDay.date())) {
            return;
        }
        // Covers both a live train's own trip and MTA's duplicate copies of one trip,
        // which share route, platform and time.
        String visitKey = visitKey(trip.routeId(), stopTime.stopId(), arrivalTime);
        boolean alreadyListed = !coveredVisits.add(visitKey);
        if (alreadyListed) {
            return;
        }
        String lastStationId = lastStationIdOf(trip.tripId());
        arrivals.add(new Arrival(trip.routeId(), trip.direction(), labelFor(stopTime.stopId(), trip.direction()),
                trip.headsign(), lastStationId, stopTime.stopId(), arrivalTime, departureTime,
                TimeSource.SCHEDULED, trip.tripId(), null));
    }

    private boolean isLastStop(StopTime stopTime) {
        List<StopTime> tripStops = schedule.stopTimesForTrip(stopTime.tripId());
        StopTime lastStop = tripStops.get(tripStops.size() - 1);
        return lastStop.stopSequence() == stopTime.stopSequence();
    }

    private static String visitKey(String routeId, String platformId, Instant time) {
        return routeId + " " + platformId + " " + time.getEpochSecond();
    }
}
