package io.github.ajetli.subway.schedule;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Everything read from one version of the schedule zip, held in memory. */
public class Schedule {

    private final Map<String, Stop> stopsById;
    private final Map<String, Route> routesById;
    private final Map<String, Trip> tripsById;
    private final Map<String, List<StopTime>> stopTimesByTripId;
    private final Map<String, ServiceCalendar> calendarsByServiceId;
    private final List<ServiceChange> serviceChanges;
    private final List<Transfer> transfers;

    Schedule(
            Map<String, Stop> stopsById,
            Map<String, Route> routesById,
            Map<String, Trip> tripsById,
            Map<String, List<StopTime>> stopTimesByTripId,
            Map<String, ServiceCalendar> calendarsByServiceId,
            List<ServiceChange> serviceChanges,
            List<Transfer> transfers) {
        this.stopsById = stopsById;
        this.routesById = routesById;
        this.tripsById = tripsById;
        this.stopTimesByTripId = stopTimesByTripId;
        this.calendarsByServiceId = calendarsByServiceId;
        this.serviceChanges = serviceChanges;
        this.transfers = transfers;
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

    /** The trip's stops in the order the train visits them. Empty if the trip doesn't exist. */
    public List<StopTime> stopTimesForTrip(String tripId) {
        return stopTimesByTripId.getOrDefault(tripId, List.of());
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
}
