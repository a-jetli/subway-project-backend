package io.github.ajetli.subway.api;

import io.github.ajetli.subway.alerts.ClosedTrack;
import io.github.ajetli.subway.routing.Journey;
import io.github.ajetli.subway.routing.Journey.Leg;
import io.github.ajetli.subway.routing.Journey.RideStop;
import io.github.ajetli.subway.routing.Journey.Wait;
import io.github.ajetli.subway.routing.TransitNetwork;
import io.github.ajetli.subway.routing.TripEnd;
import io.github.ajetli.subway.routing.TripPlan;
import io.github.ajetli.subway.routing.TripPlanner;
import io.github.ajetli.subway.routing.Walking;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.StationComplex;
import io.github.ajetli.subway.schedule.Stop;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Answers GET /api/trips for one schedule. A trip end in the request is a station complexId like "611",
 * a station groupId like "164+318", or a place as "latitude,longitude", like "40.7484,-73.9857".
 * No HTTP here, so it's easy to test.
 */
class TripSearch {

    // The subway's area plus about 1.5 km, the same box place search uses. A point outside it is a mistake.
    private static final double SOUTH = 40.50;
    private static final double NORTH = 40.92;
    private static final double WEST = -74.27;
    private static final double EAST = -73.73;

    /**
     * One end of the request: what the planner needs, the complexes it covers (empty for a place),
     * and the place's coordinates when it is one.
     */
    private record End(TripEnd tripEnd, List<StationComplex> complexes, double latitude, double longitude) {

        boolean isStation() {
            return !complexes.isEmpty();
        }
    }

    private final Schedule schedule;
    private final TransitNetwork network;
    private final TripPlanner planner;

    /** Builds the planner's network, which reads every trip in the schedule, so make one per schedule. */
    TripSearch(Schedule schedule) {
        this.schedule = schedule;
        this.network = new TransitNetwork(schedule);
        this.planner = new TripPlanner(network);
    }

    Schedule schedule() {
        return schedule;
    }

    ApiJson.TripPlan plan(String fromText, String toText, Instant leaveAt, ClosedTrack closedTrack) throws BadRequestException {
        End from = parseEnd("from", fromText);
        End to = parseEnd("to", toText);
        if (sharesAComplex(from, to)) {
            throw new BadRequestException("from and to are the same station.");
        }
        refuseIfCloseEnoughToWalk(from, to);
        TripPlan plan = planner.plan(from.tripEnd(), to.tripEnd(), leaveAt, closedTrack);
        List<ApiJson.Journey> journeys = new ArrayList<>();
        for (Journey journey : plan.journeys()) {
            journeys.add(toJourneyJson(journey, from, to));
        }
        return new ApiJson.TripPlan(leaveAt, journeys, plan.closuresAvoided());
    }

    private static boolean sharesAComplex(End from, End to) {
        for (StationComplex fromComplex : from.complexes()) {
            if (to.complexes().contains(fromComplex)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Every trip takes a train, so a place within 800 m of the other end would get a ride out and back (owner,
     * 2026-12-04: refuse it instead). Two stations always get a trip: riding one stop is a real ride.
     */
    private void refuseIfCloseEnoughToWalk(End from, End to) throws BadRequestException {
        boolean bothStations = from.isStation() && to.isStation();
        if (bothStations) {
            return;
        }
        if (closestMeters(from, to) <= Walking.NEARBY_METERS) {
            throw new BadRequestException("from and to are close enough to walk.");
        }
    }

    private record Point(double latitude, double longitude) {
    }

    private double closestMeters(End from, End to) {
        double closest = Double.MAX_VALUE;
        for (Point fromPoint : pointsOf(from)) {
            for (Point toPoint : pointsOf(to)) {
                double meters = Walking.metersBetween(fromPoint.latitude(), fromPoint.longitude(),
                        toPoint.latitude(), toPoint.longitude());
                closest = Math.min(closest, meters);
            }
        }
        return closest;
    }

    /** A place is one point. A station end is every station in every member complex. */
    private List<Point> pointsOf(End end) {
        List<Point> points = new ArrayList<>();
        if (!end.isStation()) {
            points.add(new Point(end.latitude(), end.longitude()));
            return points;
        }
        for (StationComplex complex : end.complexes()) {
            for (String stationId : complex.stationIds()) {
                Stop station = schedule.findStop(stationId).orElseThrow();
                points.add(new Point(station.latitude(), station.longitude()));
            }
        }
        return points;
    }

    private End parseEnd(String name, String text) throws BadRequestException {
        if (text == null || text.isBlank()) {
            throw new BadRequestException(name + " is missing. Use a station complexId, groupId, or latitude,longitude.");
        }
        if (text.contains(",")) {
            return parsePlace(name, text);
        }
        return parseStationEnd(name, text);
    }

    private End parseStationEnd(String name, String text) throws BadRequestException {
        List<StationComplex> complexes = findComplexes(name, text);
        Set<String> stationIds = new HashSet<>();
        for (StationComplex complex : complexes) {
            stationIds.addAll(complex.stationIds());
        }
        TripEnd tripEnd = TripEnd.stations(stationIds);
        return new End(tripEnd, complexes, 0, 0);
    }

    private List<StationComplex> findComplexes(String name, String text) throws BadRequestException {
        if (text.contains("+")) {
            Optional<List<StationComplex>> group = schedule.findGroup(text);
            if (group.isEmpty()) {
                throw new BadRequestException("No station with groupId " + text + " (" + name + ").");
            }
            return group.get();
        }
        Optional<StationComplex> complex = schedule.findComplex(text);
        if (complex.isEmpty()) {
            throw new BadRequestException("No station with complexId " + text + " (" + name + ").");
        }
        return List.of(complex.get());
    }

    private End parsePlace(String name, String text) throws BadRequestException {
        String[] parts = text.split(",", -1);
        if (parts.length != 2) {
            throw new BadRequestException(name + " must be latitude,longitude, like 40.7484,-73.9857.");
        }
        double latitude;
        double longitude;
        try {
            latitude = Double.parseDouble(parts[0].trim());
            longitude = Double.parseDouble(parts[1].trim());
        } catch (NumberFormatException e) {
            throw new BadRequestException(name + " must be latitude,longitude, like 40.7484,-73.9857.");
        }
        boolean insideNewYork = latitude >= SOUTH && latitude <= NORTH && longitude >= WEST && longitude <= EAST;
        if (!insideNewYork) {
            throw new BadRequestException(name + " is outside New York City.");
        }
        TripEnd tripEnd = Walking.tripEndAt(network, latitude, longitude);
        return new End(tripEnd, List.of(), latitude, longitude);
    }

    private ApiJson.Journey toJourneyJson(Journey journey, End from, End to) {
        List<ApiJson.Leg> legs = new ArrayList<>();
        for (Leg leg : journey.legs()) {
            legs.add(toLegJson(leg, from, to));
        }
        ApiJson.Wait longestWait = null;
        Wait wait = journey.longestWait();
        if (wait.isLong()) {
            longestWait = new ApiJson.Wait(wait.stationName(), wait.from(), wait.until());
        }
        return new ApiJson.Journey(journey.departure(), journey.arrival(), journey.rides(), longestWait, legs);
    }

    private ApiJson.Leg toLegJson(Leg leg, End from, End to) {
        // The planner marks the rider's own place with a null station. Only a walk can start or end there.
        ApiJson.TripPoint fromPoint = pointAt(leg.fromStationId(), from);
        ApiJson.TripPoint toPoint = pointAt(leg.toStationId(), to);
        List<ApiJson.RideStop> stops = new ArrayList<>();
        for (RideStop stop : leg.stops()) {
            stops.add(new ApiJson.RideStop(stop.stationId(), schedule.complexIdOf(stop.stationId()), stop.stationName(), stop.time()));
        }
        return new ApiJson.Leg(leg.type(), leg.routeId(), leg.directionLabel(), leg.headsign(), leg.tripId(),
                fromPoint, toPoint, leg.departure(), leg.arrival(), stops);
    }

    private ApiJson.TripPoint pointAt(String stationId, End placeEnd) {
        if (stationId == null) {
            return new ApiJson.TripPoint(null, null, null, placeEnd.latitude(), placeEnd.longitude());
        }
        Stop station = schedule.findStop(stationId).orElseThrow();
        return new ApiJson.TripPoint(stationId, schedule.complexIdOf(stationId), station.name(),
                station.latitude(), station.longitude());
    }
}
