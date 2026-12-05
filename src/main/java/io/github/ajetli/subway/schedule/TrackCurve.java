package io.github.ajetli.subway.schedule;

import java.util.List;

/**
 * The simplified track curve between two neighboring stations, from firstStationId to secondStationId.
 * The first and last points are the two stations' own coordinates.
 */
public record TrackCurve(String firstStationId, String secondStationId, List<Point> points) {

    public record Point(double latitude, double longitude) {
    }
}
