package io.github.ajetli.subway.schedule;

import java.util.List;

/**
 * A whole station as a rider sees it: one or more GTFS stations joined by passageways.
 * Times Sq-42 St is one complex holding five GTFS stations (1 2 3, 7, N Q R W, S, and A C E).
 * The position is the average of its stations' positions.
 */
public record StationComplex(String complexId, String name, double latitude, double longitude, List<String> stationIds) {
}
