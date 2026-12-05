package io.github.ajetli.subway.schedule;

import io.github.ajetli.subway.schedule.TrackCurve.Point;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Slices MTA's shapes into one simplified track curve per pair of neighboring stations.
 * Pairs with no shape are left out; the frontend draws those straight.
 */
public class TrackCurves {

    static final double SIMPLIFY_TOLERANCE_METERS = 3.0;

    // Equirectangular meters around NYC (latitude 40.7 deg): flat-map approximation is accurate
    // enough over a few kilometers for snapping stations to shapes and 3 m curve thinning.
    private static final double METERS_PER_DEGREE_LATITUDE = 111_320.0;
    private static final double NYC_LATITUDE_DEGREES = 40.7;
    private static final double METERS_PER_DEGREE_LONGITUDE =
            METERS_PER_DEGREE_LATITUDE * Math.cos(Math.toRadians(NYC_LATITUDE_DEGREES));

    private TrackCurves() {
    }

    public static List<TrackCurve> from(Schedule schedule) {
        List<PatternCount> patternsMostTripsFirst = countPatternsMostTripsFirst(schedule);
        Map<StationPair, RawPiece> bestPieceByPair = pickBestPiecePerPair(schedule, patternsMostTripsFirst);
        Map<StationPair, OrderedPair> southboundOrderByPair = southboundOrientations(schedule);

        List<TrackCurve> curves = new ArrayList<>();
        for (Map.Entry<StationPair, RawPiece> entry : bestPieceByPair.entrySet()) {
            OrderedPair orientation = southboundOrderByPair.get(entry.getKey());
            curves.add(buildCurve(schedule, entry.getValue(), orientation));
        }
        curves.sort(Comparator.comparing(TrackCurve::firstStationId)
                .thenComparing(TrackCurve::secondStationId));
        return List.copyOf(curves);
    }

    private static List<PatternCount> countPatternsMostTripsFirst(Schedule schedule) {
        Map<ShapePattern, Integer> tripCounts = new HashMap<>();
        for (Trip trip : schedule.trips()) {
            String shapeId = trip.shapeId();
            if (shapeId == null || schedule.shapePoints(shapeId).isEmpty()) {
                continue;
            }
            List<String> stationIds = schedule.stationIdsForTrip(trip.tripId());
            if (stationIds.size() < 2) {
                continue;
            }
            ShapePattern pattern = new ShapePattern(shapeId, stationIds);
            tripCounts.put(pattern, tripCounts.getOrDefault(pattern, 0) + 1);
        }
        List<PatternCount> ranked = new ArrayList<>();
        for (Map.Entry<ShapePattern, Integer> entry : tripCounts.entrySet()) {
            ranked.add(new PatternCount(entry.getKey(), entry.getValue()));
        }
        // Tie-break by shapeId and station list so equal trip counts still pick the same piece every run.
        ranked.sort(Comparator.comparingInt(PatternCount::tripCount).reversed()
                .thenComparing(item -> item.pattern().shapeId())
                .thenComparing(item -> String.join(" ", item.pattern().stationIds())));
        return ranked;
    }

    private static Map<StationPair, RawPiece> pickBestPiecePerPair(
            Schedule schedule, List<PatternCount> patternsMostTripsFirst) {
        Map<StationPair, RawPiece> bestPieceByPair = new HashMap<>();
        for (PatternCount item : patternsMostTripsFirst) {
            ShapePattern pattern = item.pattern();
            List<ShapePoint> shapePoints = schedule.shapePoints(pattern.shapeId());
            List<String> stationIds = pattern.stationIds();
            int[] matchedIndexes = matchStationsToShape(schedule, stationIds, shapePoints);
            if (matchedIndexes == null) {
                continue;
            }
            for (int index = 0; index < stationIds.size() - 1; index++) {
                String fromStationId = stationIds.get(index);
                String toStationId = stationIds.get(index + 1);
                if (fromStationId.equals(toStationId)) {
                    continue;
                }
                StationPair pairKey = StationPair.of(fromStationId, toStationId);
                if (bestPieceByPair.containsKey(pairKey)) {
                    continue;
                }
                List<Point> interiorPoints = sliceInteriorPoints(
                        shapePoints, matchedIndexes[index], matchedIndexes[index + 1]);
                bestPieceByPair.put(pairKey, new RawPiece(fromStationId, toStationId, interiorPoints));
            }
        }
        return bestPieceByPair;
    }

    // Search forward from the previous station's shape point so loops and out-and-back shapes
    // match each visit in travel order instead of jumping back to an earlier pass.
    private static int[] matchStationsToShape(
            Schedule schedule, List<String> stationIds, List<ShapePoint> shapePoints) {
        int[] matchedIndexes = new int[stationIds.size()];
        int searchStart = 0;
        for (int index = 0; index < stationIds.size(); index++) {
            Optional<Stop> station = schedule.findStop(stationIds.get(index));
            if (station.isEmpty()) {
                return null;
            }
            int nearestIndex = nearestPointIndex(
                    shapePoints, searchStart, station.get().latitude(), station.get().longitude());
            matchedIndexes[index] = nearestIndex;
            searchStart = nearestIndex;
        }
        return matchedIndexes;
    }

    private static int nearestPointIndex(
            List<ShapePoint> points, int startIndex, double latitude, double longitude) {
        int bestIndex = startIndex;
        double bestDistanceSquared = Double.POSITIVE_INFINITY;
        for (int index = startIndex; index < points.size(); index++) {
            ShapePoint point = points.get(index);
            double deltaY = (point.latitude() - latitude) * METERS_PER_DEGREE_LATITUDE;
            double deltaX = (point.longitude() - longitude) * METERS_PER_DEGREE_LONGITUDE;
            double distanceSquared = deltaX * deltaX + deltaY * deltaY;
            if (distanceSquared < bestDistanceSquared) {
                bestDistanceSquared = distanceSquared;
                bestIndex = index;
            }
        }
        return bestIndex;
    }

    // Keep only the points strictly between the two matched endpoints, because both ends are
    // replaced by the two stations' own coordinates.
    private static List<Point> sliceInteriorPoints(
            List<ShapePoint> shapePoints, int startIndex, int endIndex) {
        List<Point> interior = new ArrayList<>();
        for (int index = startIndex + 1; index < endIndex; index++) {
            ShapePoint point = shapePoints.get(index);
            interior.add(new Point(point.latitude(), point.longitude()));
        }
        return interior;
    }

    private static Map<StationPair, OrderedPair> southboundOrientations(Schedule schedule) {
        Map<String, Set<List<String>>> pathsByRouteId = new TreeMap<>();
        for (Trip trip : schedule.trips()) {
            List<String> path = schedule.southboundPath(trip);
            if (path.size() < 2) {
                continue;
            }
            Set<List<String>> routePaths = pathsByRouteId.get(trip.routeId());
            if (routePaths == null) {
                routePaths = new HashSet<>();
                pathsByRouteId.put(trip.routeId(), routePaths);
            }
            routePaths.add(path);
        }
        Map<StationPair, OrderedPair> orientations = new HashMap<>();
        for (Set<List<String>> routePaths : pathsByRouteId.values()) {
            List<List<String>> sortedPaths = new ArrayList<>(routePaths);
            sortedPaths.sort(Comparator.comparing(path -> String.join(" ", path)));
            for (List<String> path : sortedPaths) {
                for (int index = 0; index < path.size() - 1; index++) {
                    String first = path.get(index);
                    String second = path.get(index + 1);
                    if (first.equals(second)) {
                        continue;
                    }
                    orientations.putIfAbsent(StationPair.of(first, second), new OrderedPair(first, second));
                }
            }
        }
        return orientations;
    }

    private static TrackCurve buildCurve(Schedule schedule, RawPiece piece, OrderedPair orientation) {
        String firstStationId = piece.fromStationId();
        String secondStationId = piece.toStationId();
        boolean reverse = false;
        if (orientation != null) {
            firstStationId = orientation.firstStationId();
            secondStationId = orientation.secondStationId();
            reverse = !firstStationId.equals(piece.fromStationId());
        }
        List<Point> interior = new ArrayList<>(piece.interiorPoints());
        if (reverse) {
            Collections.reverse(interior);
        }
        Stop firstStation = schedule.findStop(firstStationId).orElseThrow();
        Stop secondStation = schedule.findStop(secondStationId).orElseThrow();

        List<Point> fullCurve = new ArrayList<>(interior.size() + 2);
        fullCurve.add(new Point(firstStation.latitude(), firstStation.longitude()));
        fullCurve.addAll(interior);
        fullCurve.add(new Point(secondStation.latitude(), secondStation.longitude()));

        List<Point> simplified = simplify(fullCurve, SIMPLIFY_TOLERANCE_METERS);
        return new TrackCurve(firstStationId, secondStationId, simplified);
    }

    /** Douglas-Peucker line simplification. Always keeps the first and last points. */
    static List<Point> simplify(List<Point> points, double toleranceMeters) {
        if (points.size() <= 2) {
            return List.copyOf(points);
        }
        Point start = points.get(0);
        Point end = points.get(points.size() - 1);
        int farthestIndex = -1;
        double maxDistanceMeters = -1.0;
        for (int index = 1; index < points.size() - 1; index++) {
            double distanceMeters = distanceToSegmentMeters(points.get(index), start, end);
            if (distanceMeters > maxDistanceMeters) {
                maxDistanceMeters = distanceMeters;
                farthestIndex = index;
            }
        }
        if (maxDistanceMeters <= toleranceMeters) {
            return List.of(start, end);
        }
        List<Point> leftHalf = simplify(points.subList(0, farthestIndex + 1), toleranceMeters);
        List<Point> rightHalf = simplify(points.subList(farthestIndex, points.size()), toleranceMeters);
        List<Point> combined = new ArrayList<>(leftHalf.size() + rightHalf.size() - 1);
        combined.addAll(leftHalf);
        for (int index = 1; index < rightHalf.size(); index++) {
            combined.add(rightHalf.get(index));
        }
        return List.copyOf(combined);
    }

    private static double distanceToSegmentMeters(Point point, Point start, Point end) {
        double segmentX = (end.longitude() - start.longitude()) * METERS_PER_DEGREE_LONGITUDE;
        double segmentY = (end.latitude() - start.latitude()) * METERS_PER_DEGREE_LATITUDE;
        double pointX = (point.longitude() - start.longitude()) * METERS_PER_DEGREE_LONGITUDE;
        double pointY = (point.latitude() - start.latitude()) * METERS_PER_DEGREE_LATITUDE;
        double segmentLengthSquared = segmentX * segmentX + segmentY * segmentY;
        if (segmentLengthSquared == 0.0) {
            return Math.hypot(pointX, pointY);
        }
        double projection = (pointX * segmentX + pointY * segmentY) / segmentLengthSquared;
        double clamped = Math.max(0.0, Math.min(1.0, projection));
        double nearestX = clamped * segmentX;
        double nearestY = clamped * segmentY;
        return Math.hypot(pointX - nearestX, pointY - nearestY);
    }

    private record ShapePattern(String shapeId, List<String> stationIds) {
    }

    private record PatternCount(ShapePattern pattern, int tripCount) {
    }

    private record RawPiece(String fromStationId, String toStationId, List<Point> interiorPoints) {
    }

    private record OrderedPair(String firstStationId, String secondStationId) {
    }

    /** Unordered pair of two station IDs, stored in alphabetical order so (A, B) equals (B, A). */
    private record StationPair(String first, String second) {

        static StationPair of(String stationA, String stationB) {
            if (stationA.compareTo(stationB) <= 0) {
                return new StationPair(stationA, stationB);
            }
            return new StationPair(stationB, stationA);
        }
    }
}
