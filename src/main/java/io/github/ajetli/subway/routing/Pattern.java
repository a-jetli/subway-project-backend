package io.github.ajetli.subway.routing;

import io.github.ajetli.subway.schedule.Trip;
import java.util.List;

/**
 * One sequence of stations and every trip, on any day, that stops at exactly those stations in that order.
 *
 * A class, not a record, on purpose. A record compares and hashes its contents, so every map lookup by
 * pattern would hash thousands of trips. Each pattern is created once, so being the same object is enough.
 */
public class Pattern {

    private final List<String> stationIds;
    private final List<Trip> trips;

    Pattern(List<String> stationIds, List<Trip> trips) {
        this.stationIds = List.copyOf(stationIds);
        this.trips = List.copyOf(trips);
    }

    public List<String> stationIds() {
        return stationIds;
    }

    public List<Trip> trips() {
        return trips;
    }
}
