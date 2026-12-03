package io.github.ajetli.subway.schedule;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * One version of the schedule, held in memory.
 * Built by ScheduleParser from a zip, or by ScheduleStore from Postgres.
 */
public class Schedule {

    private static final String UNLISTED_COMPLEX_PREFIX = "unlisted-";

    private final Map<String, Stop> stopsById;
    private final Map<String, Route> routesById;
    private final Map<String, Trip> tripsById;
    private final Map<String, List<StopTime>> stopTimesByTripId;
    private final Map<String, ServiceCalendar> calendarsByServiceId;
    private final List<ServiceChange> serviceChanges;
    private final List<Transfer> transfers;
    private final Map<String, StationDetails> detailsByStationId;

    // Built once here from the maps above, so lookups by station or stop don't scan every row.
    private final Map<String, List<Stop>> platformsByStationId = new HashMap<>();
    private final Map<String, List<StopTime>> stopTimesByStopId = new HashMap<>();
    private final Map<String, Set<String>> routeIdsByStationId = new HashMap<>();
    private final Map<String, StationComplex> complexesById = new HashMap<>();
    private final Map<String, Map<LocalDate, ServiceChangeType>> serviceChangesByServiceId = new HashMap<>();

    Schedule(
            Map<String, Stop> stopsById,
            Map<String, Route> routesById,
            Map<String, Trip> tripsById,
            Map<String, List<StopTime>> stopTimesByTripId,
            Map<String, ServiceCalendar> calendarsByServiceId,
            List<ServiceChange> serviceChanges,
            List<Transfer> transfers,
            Map<String, StationDetails> detailsByStationId) {
        this.stopsById = stopsById;
        this.routesById = routesById;
        this.tripsById = tripsById;
        this.stopTimesByTripId = stopTimesByTripId;
        this.calendarsByServiceId = calendarsByServiceId;
        this.serviceChanges = serviceChanges;
        this.transfers = transfers;
        this.detailsByStationId = detailsByStationId;
        indexServiceChanges();
        sortEachTripByStopSequence();
        groupPlatformsByStation();
        groupStopTimesByStop();
        collectRoutesAtEachStation();
        buildComplexes();
    }

    private void indexServiceChanges() {
        for (ServiceChange serviceChange : serviceChanges) {
            Map<LocalDate, ServiceChangeType> changesByDate = serviceChangesByServiceId.get(serviceChange.serviceId());
            if (changesByDate == null) {
                changesByDate = new HashMap<>();
                serviceChangesByServiceId.put(serviceChange.serviceId(), changesByDate);
            }
            // GTFS expects at most one row per service and date; keep the first if input repeats one.
            changesByDate.putIfAbsent(serviceChange.date(), serviceChange.type());
        }
    }

    // Neither stop_times.txt nor a database query promises rows in order, so each trip is sorted once here.
    private void sortEachTripByStopSequence() {
        for (List<StopTime> stopTimes : stopTimesByTripId.values()) {
            stopTimes.sort(Comparator.comparingInt(StopTime::stopSequence));
        }
    }

    private void groupPlatformsByStation() {
        for (Stop stop : stopsById.values()) {
            if (stop.isStation()) {
                continue;
            }
            List<Stop> platforms = platformsByStationId.get(stop.parentStationId());
            if (platforms == null) {
                platforms = new ArrayList<>();
                platformsByStationId.put(stop.parentStationId(), platforms);
            }
            platforms.add(stop);
        }
    }

    private void groupStopTimesByStop() {
        for (List<StopTime> tripStopTimes : stopTimesByTripId.values()) {
            for (StopTime stopTime : tripStopTimes) {
                List<StopTime> stopTimesAtStop = stopTimesByStopId.get(stopTime.stopId());
                if (stopTimesAtStop == null) {
                    stopTimesAtStop = new ArrayList<>();
                    stopTimesByStopId.put(stopTime.stopId(), stopTimesAtStop);
                }
                stopTimesAtStop.add(stopTime);
            }
        }
    }

    private void collectRoutesAtEachStation() {
        for (List<StopTime> tripStopTimes : stopTimesByTripId.values()) {
            String routeId = tripsById.get(tripStopTimes.get(0).tripId()).routeId();
            for (StopTime stopTime : tripStopTimes) {
                String stationId = stationIdOf(stopTime.stopId());
                Set<String> routeIds = routeIdsByStationId.get(stationId);
                if (routeIds == null) {
                    routeIds = new TreeSet<>();
                    routeIdsByStationId.put(stationId, routeIds);
                }
                routeIds.add(routeId);
            }
        }
    }

    private void buildComplexes() {
        Map<String, List<Stop>> stationsByComplexId = new TreeMap<>();
        List<String> unlistedStationIds = new ArrayList<>();
        for (Stop stop : stopsById.values()) {
            if (!stop.isStation()) {
                continue;
            }
            if (!detailsByStationId.containsKey(stop.stopId())) {
                unlistedStationIds.add(stop.stopId());
            }
            String complexId = complexIdOf(stop.stopId());
            List<Stop> stations = stationsByComplexId.get(complexId);
            if (stations == null) {
                stations = new ArrayList<>();
                stationsByComplexId.put(complexId, stations);
            }
            stations.add(stop);
        }
        if (!unlistedStationIds.isEmpty()) {
            Collections.sort(unlistedStationIds);
            System.err.println("Warning: stations missing from MTA's stations file: "
                    + String.join(", ", unlistedStationIds));
        }
        for (Map.Entry<String, List<Stop>> entry : stationsByComplexId.entrySet()) {
            complexesById.put(entry.getKey(), toComplex(entry.getKey(), entry.getValue()));
        }
    }

    private static StationComplex toComplex(String complexId, List<Stop> stations) {
        stations.sort(Comparator.comparing(Stop::stopId));
        Set<String> names = new LinkedHashSet<>();
        List<String> stationIds = new ArrayList<>();
        double latitudeSum = 0;
        double longitudeSum = 0;
        for (Stop station : stations) {
            names.add(station.name());
            stationIds.add(station.stopId());
            latitudeSum += station.latitude();
            longitudeSum += station.longitude();
        }
        String name = String.join(" / ", names);
        return new StationComplex(complexId, name,
                latitudeSum / stations.size(), longitudeSum / stations.size(), List.copyOf(stationIds));
    }

    public Optional<Stop> findStop(String stopId) {
        return Optional.ofNullable(stopsById.get(stopId));
    }

    public Optional<Route> findRoute(String routeId) {
        return Optional.ofNullable(routesById.get(routeId));
    }

    public Optional<Trip> findTrip(String tripId) {
        return Optional.ofNullable(tripsById.get(tripId));
    }

    /** Every stop, stations and platforms both, read-only. */
    public Collection<Stop> stops() {
        return Collections.unmodifiableCollection(stopsById.values());
    }

    public Collection<Route> routes() {
        return Collections.unmodifiableCollection(routesById.values());
    }

    public Collection<Trip> trips() {
        return Collections.unmodifiableCollection(tripsById.values());
    }

    public Collection<ServiceCalendar> calendars() {
        return Collections.unmodifiableCollection(calendarsByServiceId.values());
    }

    public List<ServiceChange> serviceChanges() {
        return Collections.unmodifiableList(serviceChanges);
    }

    public List<Transfer> transfers() {
        return Collections.unmodifiableList(transfers);
    }

    /** The trip's stops in the order the train visits them. Empty if the trip doesn't exist. */
    public List<StopTime> stopTimesForTrip(String tripId) {
        List<StopTime> stopTimes = stopTimesByTripId.getOrDefault(tripId, List.of());
        return Collections.unmodifiableList(stopTimes);
    }

    /** Every scheduled visit to one platform, on every service day, in no particular order. */
    public List<StopTime> stopTimesAtStop(String stopId) {
        List<StopTime> stopTimes = stopTimesByStopId.getOrDefault(stopId, List.of());
        return Collections.unmodifiableList(stopTimes);
    }

    /** The station a stop belongs to: the parent of a platform, or the stop itself if it's a station. */
    public String stationIdOf(String stopId) {
        Stop stop = stopsById.get(stopId);
        if (stop == null || stop.isStation()) {
            return stopId;
        }
        return stop.parentStationId();
    }

    /**
     * The complex a station belongs to. A station MTA's stations file doesn't list gets its own
     * fallback ID prefixed with "unlisted-", so it can't collide with MTA's numeric complex IDs.
     */
    public String complexIdOf(String stationId) {
        StationDetails details = detailsByStationId.get(stationId);
        if (details == null) {
            return UNLISTED_COMPLEX_PREFIX + stationId;
        }
        return details.complexId();
    }

    /** Every complex, read-only. */
    public Collection<StationComplex> complexes() {
        return Collections.unmodifiableCollection(complexesById.values());
    }

    public Optional<StationComplex> findComplex(String complexId) {
        return Optional.ofNullable(complexesById.get(complexId));
    }

    /** Every route that stops at the station on any day, in ID order. Empty for an unknown station. */
    public Set<String> routeIdsAt(String stationId) {
        Set<String> routeIds = routeIdsByStationId.getOrDefault(stationId, Set.of());
        return Collections.unmodifiableSet(routeIds);
    }

    /** MTA's details for a station: its complex and sign labels. Empty if the stations file doesn't list it. */
    public Optional<StationDetails> findStationDetails(String stationId) {
        return Optional.ofNullable(detailsByStationId.get(stationId));
    }

    /** The platform sign text for one direction at a station, like "Downtown". Empty if MTA doesn't list the station. */
    public Optional<String> directionLabel(String stationId, Direction direction) {
        StationDetails details = detailsByStationId.get(stationId);
        if (details == null) {
            return Optional.empty();
        }
        if (direction == Direction.NORTH) {
            return Optional.of(details.northLabel());
        }
        return Optional.of(details.southLabel());
    }

    /** A station's platforms, like 101N and 101S for station 101. Empty for an unknown station. */
    public List<Stop> platformsAt(String stationId) {
        List<Stop> platforms = platformsByStationId.getOrDefault(stationId, List.of());
        return Collections.unmodifiableList(platforms);
    }

    /**
     * Whether trains with this serviceId run on this date.
     * A calendar_dates.txt row for that exact date wins over the weekly pattern in calendar.txt.
     */
    public boolean runsOn(String serviceId, LocalDate date) {
        Map<LocalDate, ServiceChangeType> changesByDate = serviceChangesByServiceId.get(serviceId);
        if (changesByDate != null) {
            ServiceChangeType changeType = changesByDate.get(date);
            if (changeType != null) {
                return changeType == ServiceChangeType.ADDED;
            }
        }
        ServiceCalendar calendar = calendarsByServiceId.get(serviceId);
        if (calendar == null) {
            return false;
        }
        boolean withinDateRange = !date.isBefore(calendar.startDate()) && !date.isAfter(calendar.endDate());
        boolean runsThatWeekday = calendar.daysOfWeek().contains(date.getDayOfWeek());
        return withinDateRange && runsThatWeekday;
    }

    public int stopCount() {
        return stopsById.size();
    }

    public int routeCount() {
        return routesById.size();
    }

    public int tripCount() {
        return tripsById.size();
    }

    public int stopTimeCount() {
        int total = 0;
        for (List<StopTime> stopTimes : stopTimesByTripId.values()) {
            total += stopTimes.size();
        }
        return total;
    }

    public int calendarCount() {
        return calendarsByServiceId.size();
    }

    public int serviceChangeCount() {
        return serviceChanges.size();
    }

    public int transferCount() {
        return transfers.size();
    }

    public int complexCount() {
        return complexesById.size();
    }
}
