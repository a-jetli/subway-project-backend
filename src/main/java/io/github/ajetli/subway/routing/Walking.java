package io.github.ajetli.subway.routing;

import io.github.ajetli.subway.schedule.Stop;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Walking between a place and a station, as a straight line. There is no street map, so a walk is the
 * straight-line distance at an average walking speed, plus 20% for crossings and corners (decided 2026-12-03).
 * Rivers aren't known either: a place in Long Island City can be sent to a Manhattan station across the water.
 */
public class Walking {

    // 4.8 km/h, a common average walking speed.
    static final double METERS_PER_SECOND = 4.8 * 1000 / 3600;
    static final double DETOUR_FACTOR = 1.2;
    public static final double NEARBY_METERS = 800;
    // Parts of eastern Queens and Staten Island have no station within NEARBY_METERS. They still get the closest few.
    static final int CLOSEST_WHEN_NONE_NEARBY = 3;

    private static final double EARTH_RADIUS_METERS = 6_371_000;

    private Walking() {
    }

    /**
     * A place as a trip end: every station with trains within 800 m, or the 3 closest stations
     * when none is that close.
     */
    public static TripEnd tripEndAt(TransitNetwork network, double latitude, double longitude) {
        List<StationDistance> distances = distancesToStationsWithTrains(network, latitude, longitude);
        distances.sort(Comparator.comparingDouble(StationDistance::meters).thenComparing(StationDistance::stationId));

        Map<String, Integer> nearby = new HashMap<>();
        for (StationDistance distance : distances) {
            if (distance.meters() <= NEARBY_METERS) {
                nearby.put(distance.stationId(), secondsToWalk(distance.meters()));
            }
        }
        if (!nearby.isEmpty()) {
            return TripEnd.place(nearby);
        }

        Map<String, Integer> closest = new HashMap<>();
        int closestCount = Math.min(CLOSEST_WHEN_NONE_NEARBY, distances.size());
        for (int index = 0; index < closestCount; index++) {
            StationDistance distance = distances.get(index);
            closest.put(distance.stationId(), secondsToWalk(distance.meters()));
        }
        return TripEnd.place(closest);
    }

    private record StationDistance(String stationId, double meters) {
    }

    private static List<StationDistance> distancesToStationsWithTrains(TransitNetwork network, double latitude, double longitude) {
        List<StationDistance> distances = new ArrayList<>();
        for (Stop stop : network.schedule().stops()) {
            boolean hasTrains = !network.patternStopsAt(stop.stopId()).isEmpty();
            if (!stop.isStation() || !hasTrains) {
                continue;
            }
            double meters = metersBetween(latitude, longitude, stop.latitude(), stop.longitude());
            distances.add(new StationDistance(stop.stopId(), meters));
        }
        return distances;
    }

    static int secondsToWalk(double straightLineMeters) {
        double walkedMeters = straightLineMeters * DETOUR_FACTOR;
        return (int) Math.ceil(walkedMeters / METERS_PER_SECOND);
    }

    /** The great-circle distance (haversine formula). Over a few kilometers it's within a meter of a flat map. */
    public static double metersBetween(double latitude1, double longitude1, double latitude2, double longitude2) {
        double latitudeChange = Math.toRadians(latitude2 - latitude1);
        double longitudeChange = Math.toRadians(longitude2 - longitude1);
        double a = Math.pow(Math.sin(latitudeChange / 2), 2)
                + Math.cos(Math.toRadians(latitude1)) * Math.cos(Math.toRadians(latitude2))
                * Math.pow(Math.sin(longitudeChange / 2), 2);
        double centralAngle = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return EARTH_RADIUS_METERS * centralAngle;
    }
}
