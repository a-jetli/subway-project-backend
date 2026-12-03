package io.github.ajetli.subway.schedule;

/**
 * What MTA's stations file adds to one GTFS station: the complex it belongs to, and the text on its
 * platform signs for each direction, like "Uptown" and "Downtown", or "Queens" and "Hudson Yards" on the 7.
 */
public record StationDetails(String stationId, String complexId, String northLabel, String southLabel) {
}
