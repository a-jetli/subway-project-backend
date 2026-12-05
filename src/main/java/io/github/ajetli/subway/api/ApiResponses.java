package io.github.ajetli.subway.api;

import io.github.ajetli.subway.alerts.ActivePeriod;
import io.github.ajetli.subway.alerts.Alert;
import io.github.ajetli.subway.alerts.AlertsUpdater.AlertsSnapshot;
import io.github.ajetli.subway.arrivals.Arrival;
import io.github.ajetli.subway.realtime.LiveFeed;
import io.github.ajetli.subway.realtime.LiveFeedSnapshot;
import io.github.ajetli.subway.realtime.LivePosition;
import io.github.ajetli.subway.realtime.LiveStopTime;
import io.github.ajetli.subway.realtime.LiveTrip;
import io.github.ajetli.subway.realtime.MatchedTrain;
import io.github.ajetli.subway.realtime.TrainStatus;
import io.github.ajetli.subway.realtime.TripMatch;
import io.github.ajetli.subway.realtime.TripMatcher;
import io.github.ajetli.subway.schedule.Direction;
import io.github.ajetli.subway.schedule.Route;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ServiceTime;
import io.github.ajetli.subway.schedule.StationComplex;
import io.github.ajetli.subway.schedule.StationDetails;
import io.github.ajetli.subway.schedule.Stop;
import io.github.ajetli.subway.schedule.StopTime;
import io.github.ajetli.subway.schedule.TrackCurve;
import io.github.ajetli.subway.schedule.Trip;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/** Builds the API's JSON shapes from the schedule and live data. No HTTP here, so each piece is easy to test. */
public class ApiResponses {

    /** MTA's terms: tell users the data may not be real time if it lags MTA by more than a minute. */
    static final Duration STALE_AFTER = Duration.ofMinutes(1);

    private ApiResponses() {
    }

    public static List<ApiJson.Complex> stations(Schedule schedule) {
        List<ApiJson.Complex> complexes = new ArrayList<>();
        for (StationComplex complex : schedule.complexes()) {
            complexes.add(toComplexJson(schedule, complex));
        }
        complexes.sort(Comparator.comparing(ApiJson.Complex::name));
        return complexes;
    }

    private static ApiJson.Complex toComplexJson(Schedule schedule, StationComplex complex) {
        List<ApiJson.Station> stations = new ArrayList<>();
        Set<String> complexRouteIds = new TreeSet<>();
        for (String stationId : complex.stationIds()) {
            ApiJson.Station station = toStationJson(schedule, stationId);
            stations.add(station);
            complexRouteIds.addAll(station.routeIds());
        }
        return new ApiJson.Complex(complex.complexId(), schedule.groupIdOf(complex.complexId()), complex.name(),
                complex.latitude(), complex.longitude(), complexRouteIds, stations);
    }

    private static ApiJson.Station toStationJson(Schedule schedule, String stationId) {
        Stop station = schedule.findStop(stationId).orElseThrow();
        Optional<StationDetails> details = schedule.findStationDetails(stationId);
        String northLabel = null;
        String southLabel = null;
        if (details.isPresent()) {
            northLabel = details.get().northLabel();
            southLabel = details.get().southLabel();
        }
        return new ApiJson.Station(stationId, station.name(), station.latitude(), station.longitude(),
                schedule.routeIdsAt(stationId), northLabel, southLabel);
    }

    public static List<ApiJson.Route> routes(Schedule schedule) {
        List<ApiJson.Route> routes = new ArrayList<>();
        for (Route route : schedule.routes()) {
            routes.add(new ApiJson.Route(route.routeId(), route.shortName(), route.longName(),
                    route.color(), route.textColor()));
        }
        routes.sort(Comparator.comparing(ApiJson.Route::routeId));
        return routes;
    }

    public static List<ApiJson.Line> lines(Schedule schedule) {
        Map<String, Set<List<String>>> pathsByRouteId = new HashMap<>();
        for (Route route : schedule.routes()) {
            pathsByRouteId.put(route.routeId(), new HashSet<>());
        }
        for (Trip trip : schedule.trips()) {
            List<String> path = schedule.southboundPath(trip);
            if (!path.isEmpty()) {
                pathsByRouteId.get(trip.routeId()).add(path);
            }
        }
        List<ApiJson.Line> lines = new ArrayList<>();
        for (Route route : schedule.routes()) {
            Set<List<String>> paths = pathsByRouteId.get(route.routeId());
            lines.add(new ApiJson.Line(route.routeId(), withoutShortTurns(paths)));
        }
        lines.sort(Comparator.comparing(ApiJson.Line::routeId));
        return List.copyOf(lines);
    }

    public static List<ApiJson.Track> tracks(Schedule schedule) {
        List<ApiJson.Track> tracks = new ArrayList<>();
        for (TrackCurve curve : schedule.trackCurves()) {
            List<String> stationIds = List.of(curve.firstStationId(), curve.secondStationId());
            List<List<Double>> points = new ArrayList<>();
            for (TrackCurve.Point point : curve.points()) {
                points.add(List.of(roundToFiveDecimals(point.latitude()), roundToFiveDecimals(point.longitude())));
            }
            tracks.add(new ApiJson.Track(stationIds, List.copyOf(points)));
        }
        return List.copyOf(tracks);
    }

    private static double roundToFiveDecimals(double value) {
        return Math.round(value * 100_000.0) / 100_000.0;
    }

    private static List<List<String>> withoutShortTurns(Set<List<String>> paths) {
        List<List<String>> fullPaths = new ArrayList<>();
        for (List<String> path : paths) {
            if (!isShortTurn(path, paths)) {
                fullPaths.add(path);
            }
        }
        fullPaths.sort(Comparator.comparing(path -> String.join(" ", path)));
        return List.copyOf(fullPaths);
    }

    private static boolean isShortTurn(List<String> path, Set<List<String>> paths) {
        for (List<String> otherPath : paths) {
            if (otherPath.size() > path.size() && Collections.indexOfSubList(otherPath, path) >= 0) {
                return true;
            }
        }
        return false;
    }

    public static List<ApiJson.Arrival> arrivals(List<Arrival> arrivals) {
        List<ApiJson.Arrival> response = new ArrayList<>();
        for (Arrival arrival : arrivals) {
            response.add(new ApiJson.Arrival(arrival.routeId(), arrival.direction(), arrival.directionLabel(),
                    arrival.headsign(), arrival.lastStationId(), arrival.platformId(), arrival.time(),
                    arrival.departureTime(), arrival.source(), arrival.tripId(), arrival.delaySeconds()));
        }
        return response;
    }

    /**
     * Every train's last known position, joined with its live predictions (from memory) for the next stop,
     * where it's headed, and its timetable times around the next stop. A train that dropped out of the feeds
     * still shows, with no next stop.
     */
    public static List<ApiJson.Train> trains(Schedule schedule, TripMatcher tripMatcher,
                                             List<LivePosition> positions, List<LiveTrip> liveTrips) {
        Map<String, MatchedTrain> matchedTrainsByKey = new HashMap<>();
        for (MatchedTrain matchedTrain : tripMatcher.matchAll(liveTrips)) {
            LiveTrip liveTrip = matchedTrain.liveTrip();
            matchedTrainsByKey.put(tripKey(liveTrip.tripId(), liveTrip.startDate().toString()), matchedTrain);
        }
        List<ApiJson.Train> trains = new ArrayList<>();
        for (LivePosition position : positions) {
            MatchedTrain matchedTrain = matchedTrainsByKey.get(tripKey(position.tripId(), position.startDate().toString()));
            trains.add(toTrainJson(schedule, position, matchedTrain));
        }
        trains.sort(Comparator.comparing(ApiJson.Train::routeId).thenComparing(ApiJson.Train::tripId));
        return trains;
    }

    private static String tripKey(String tripId, String startDate) {
        return tripId + " " + startDate;
    }

    private static ApiJson.Train toTrainJson(Schedule schedule, LivePosition position, MatchedTrain matchedTrain) {
        String stationId = schedule.stationIdOf(position.stopId());
        Direction direction = Direction.ofPlatform(position.stopId());
        String directionLabel = schedule.directionLabel(stationId, direction).orElse(null);
        ApiJson.PreviousStop previousStop = null;
        ApiJson.NextStop nextStop = null;
        String headsign = null;
        if (matchedTrain != null) {
            LiveTrip liveTrip = matchedTrain.liveTrip();
            List<StopTime> timetable = timetableOf(schedule, matchedTrain);
            Optional<LiveStopTime> upcomingStop = nextLiveStop(position, liveTrip);
            if (upcomingStop.isPresent()) {
                nextStop = toNextStopJson(schedule, upcomingStop.get(), timetable, liveTrip.startDate());
                previousStop = previousStop(schedule, upcomingStop.get().stopId(), timetable, liveTrip.startDate());
            }
            headsign = lastStopName(schedule, liveTrip);
        }
        return new ApiJson.Train(position.tripId(), position.routeId(), direction, directionLabel, headsign,
                position.assigned(), position.status(), position.stopId(), stationName(schedule, stationId),
                schedule.complexIdOf(stationId), position.positionTime(), position.seenInFeedAt(),
                previousStop, nextStop);
    }

    /** The scheduled stops of the train's matched trip, or an empty list when it has no match. */
    private static List<StopTime> timetableOf(Schedule schedule, MatchedTrain matchedTrain) {
        Optional<TripMatch> match = matchedTrain.match();
        if (match.isEmpty()) {
            return List.of();
        }
        return schedule.stopTimesForTrip(match.get().scheduledTrip().tripId());
    }

    // MTA's list can still hold stops the train already passed, before the stop it reports.
    // So start from the reported stop when the list has it: that stop is next for a moving
    // train, and the one after it is next for a train stopped there.
    private static Optional<LiveStopTime> nextLiveStop(LivePosition position, LiveTrip liveTrip) {
        List<LiveStopTime> upcomingStops = liveTrip.upcomingStops();
        int reportedIndex = -1;
        for (int index = 0; index < upcomingStops.size(); index++) {
            if (upcomingStops.get(index).stopId().equals(position.stopId())) {
                reportedIndex = index;
                break;
            }
        }
        int nextIndex = 0;
        if (reportedIndex >= 0) {
            nextIndex = reportedIndex;
            if (position.status() == TrainStatus.STOPPED_AT) {
                nextIndex = reportedIndex + 1;
            }
        }
        if (nextIndex >= upcomingStops.size()) {
            return Optional.empty();
        }
        return Optional.of(upcomingStops.get(nextIndex));
    }

    private static ApiJson.NextStop toNextStopJson(Schedule schedule, LiveStopTime upcomingStop,
                                                   List<StopTime> timetable, LocalDate serviceDate) {
        String stationId = schedule.stationIdOf(upcomingStop.stopId());
        Instant scheduledArrival = null;
        int index = indexOfStop(timetable, upcomingStop.stopId());
        if (index >= 0) {
            scheduledArrival = ServiceTime.toInstant(serviceDate, timetable.get(index).arrivalSecondsAfterMidnight());
        }
        return new ApiJson.NextStop(upcomingStop.stopId(), stationName(schedule, stationId),
                schedule.complexIdOf(stationId), upcomingStop.bestTime(), scheduledArrival);
    }

    /** The timetable stop just before nextStopId, or null if the timetable doesn't reach nextStopId from somewhere. */
    private static ApiJson.PreviousStop previousStop(Schedule schedule, String nextStopId,
                                                     List<StopTime> timetable, LocalDate serviceDate) {
        int index = indexOfStop(timetable, nextStopId);
        if (index < 1) {
            return null;
        }
        StopTime previous = timetable.get(index - 1);
        String stationId = schedule.stationIdOf(previous.stopId());
        Instant scheduledDeparture = ServiceTime.toInstant(serviceDate, previous.departureSecondsAfterMidnight());
        return new ApiJson.PreviousStop(previous.stopId(), stationName(schedule, stationId),
                schedule.complexIdOf(stationId), scheduledDeparture);
    }

    /** Where the stop is in the timetable, or -1 if the timetable doesn't stop there. */
    private static int indexOfStop(List<StopTime> timetable, String stopId) {
        for (int i = 0; i < timetable.size(); i++) {
            if (timetable.get(i).stopId().equals(stopId)) {
                return i;
            }
        }
        return -1;
    }

    private static String lastStopName(Schedule schedule, LiveTrip liveTrip) {
        List<LiveStopTime> upcomingStops = liveTrip.upcomingStops();
        if (upcomingStops.isEmpty()) {
            return null;
        }
        String lastStopId = upcomingStops.get(upcomingStops.size() - 1).stopId();
        return stationName(schedule, schedule.stationIdOf(lastStopId));
    }

    private static String stationName(Schedule schedule, String stationId) {
        Optional<Stop> station = schedule.findStop(stationId);
        if (station.isEmpty()) {
            return stationId;
        }
        return station.get().name();
    }

    /** The alerts in effect at this moment, in MTA's order. */
    public static ApiJson.Alerts alerts(Schedule schedule, Optional<AlertsSnapshot> latest, Instant now) {
        if (latest.isEmpty()) {
            return new ApiJson.Alerts(null, List.of());
        }
        List<ApiJson.Alert> inEffect = new ArrayList<>();
        for (Alert alert : latest.get().alerts()) {
            Optional<ActivePeriod> period = alert.periodAt(now);
            if (period.isPresent()) {
                inEffect.add(alertJson(schedule, alert, period.get()));
            }
        }
        return new ApiJson.Alerts(latest.get().downloadedAt(), inEffect);
    }

    private static ApiJson.Alert alertJson(Schedule schedule, Alert alert, ActivePeriod period) {
        Instant activeUntil = period.end();
        if (period.isOpenEnded()) {
            activeUntil = null;
        }
        return new ApiJson.Alert(alert.alertId(), alert.type(), alert.headline(), alert.description(),
                alert.routeIds(), complexIdsOf(schedule, alert.stationIds()), period.start(), activeUntil);
    }

    // A station the schedule doesn't know is left out: the frontend could find no complex for it.
    private static List<String> complexIdsOf(Schedule schedule, List<String> stationIds) {
        Set<String> complexIds = new LinkedHashSet<>();
        for (String stopId : stationIds) {
            if (schedule.findStop(stopId).isEmpty()) {
                continue;
            }
            String stationId = schedule.stationIdOf(stopId);
            complexIds.add(schedule.complexIdOf(stationId));
        }
        return List.copyOf(complexIds);
    }

    /** latestSnapshots holds the newest good copy of each feed; a feed with none is missing from the map. */
    public static ApiJson.Status status(Map<LiveFeed, LiveFeedSnapshot> latestSnapshots, Instant now) {
        List<ApiJson.FeedStatus> feeds = new ArrayList<>();
        boolean anyStale = false;
        for (LiveFeed feed : LiveFeed.values()) {
            ApiJson.FeedStatus feedStatus = feedStatus(feed, latestSnapshots.get(feed), now);
            feeds.add(feedStatus);
            if (feedStatus.stale()) {
                anyStale = true;
            }
        }
        return new ApiJson.Status(now, anyStale, feeds);
    }

    private static ApiJson.FeedStatus feedStatus(LiveFeed feed, LiveFeedSnapshot snapshot, Instant now) {
        if (snapshot == null) {
            return new ApiJson.FeedStatus(feed.name(), null, null, true);
        }
        Duration age = Duration.between(snapshot.feedTimestamp(), now);
        boolean stale = age.compareTo(STALE_AFTER) > 0;
        return new ApiJson.FeedStatus(feed.name(), snapshot.feedTimestamp(), age.toSeconds(), stale);
    }
}
