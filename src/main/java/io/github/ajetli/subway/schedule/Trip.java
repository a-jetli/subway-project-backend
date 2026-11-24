package io.github.ajetli.subway.schedule;

/** A row of trips.txt: one train's run from end to end, on the days its serviceId says it runs. */
public record Trip(String tripId, String routeId, String serviceId, String headsign, Direction direction) {
}
