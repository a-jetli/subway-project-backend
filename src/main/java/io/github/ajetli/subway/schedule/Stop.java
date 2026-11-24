package io.github.ajetli.subway.schedule;

/**
 * A row of stops.txt. MTA lists each station once, with no parent, and then each of its
 * platforms once per direction (101N, 101S) with the station as the parent.
 */
public record Stop(String stopId, String name, double latitude, double longitude, String parentStationId) {

    public boolean isStation() {
        return parentStationId == null;
    }
}
