package io.github.ajetli.subway.schedule;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.ajetli.subway.schedule.TrackCurve.Point;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TrackCurvesTest {

    @TempDir
    Path tempFolder;

    @Test
    void slicesMonotonicallyAlongALoopShapeAndReplacesEndpointsWithStationCoords() throws Exception {
        // Station A is at (40.70000, -74.00000), B is 1 km north, C is 1 km east of B,
        // and the trip loops back to D just south of A so shape points pass near A again.
        // Shape points are offset ~20 m from station coordinates so snapping and endpoint replacement show clearly.
        Map<String, String> files = baseFiles(
                """
                stop_id,stop_name,stop_lat,stop_lon,location_type,parent_station
                A,Station A,40.70000,-74.00000,1,
                AS,Station A,40.70000,-74.00000,,A
                B,Station B,40.71000,-74.00000,1,
                BS,Station B,40.71000,-74.00000,,B
                C,Station C,40.71000,-73.99000,1,
                CS,Station C,40.71000,-73.99000,,C
                D,Station D,40.70030,-74.00000,1,
                DS,Station D,40.70030,-74.00000,,D
                """,
                """
                route_id,trip_id,service_id,trip_headsign,direction_id,shape_id
                1,LOOP,Weekday,Loop,1,LOOP_SHAPE
                """,
                """
                trip_id,stop_id,arrival_time,departure_time,stop_sequence
                LOOP,AS,08:00:00,08:00:00,1
                LOOP,BS,08:02:00,08:02:00,2
                LOOP,CS,08:04:00,08:04:00,3
                LOOP,DS,08:06:00,08:06:00,4
                """,
                """
                shape_id,shape_pt_sequence,shape_pt_lat,shape_pt_lon
                LOOP_SHAPE,0,40.70010,-74.00010
                LOOP_SHAPE,1,40.70500,-74.00200
                LOOP_SHAPE,2,40.70990,-74.00010
                LOOP_SHAPE,3,40.71200,-73.99500
                LOOP_SHAPE,4,40.70990,-73.99010
                LOOP_SHAPE,5,40.70500,-73.99200
                LOOP_SHAPE,6,40.70040,-73.99990
                """);

        Schedule schedule = parse(files, "A", "B", "C", "D");
        List<TrackCurve> curves = schedule.trackCurves();

        assertEquals(3, curves.size());

        TrackCurve aToB = curves.get(0);
        assertEquals("A", aToB.firstStationId());
        assertEquals("B", aToB.secondStationId());
        assertEquals(List.of(
                new Point(40.70000, -74.00000),
                new Point(40.70500, -74.00200),
                new Point(40.71000, -74.00000)), aToB.points());

        TrackCurve bToC = curves.get(1);
        assertEquals("B", bToC.firstStationId());
        assertEquals("C", bToC.secondStationId());
        assertEquals(List.of(
                new Point(40.71000, -74.00000),
                new Point(40.71200, -73.99500),
                new Point(40.71000, -73.99000)), bToC.points());

        // Monotonic search matches D to index 6 (after C at index 4), not index 0 even though index 0 is close to D.
        TrackCurve cToD = curves.get(2);
        assertEquals("C", cToD.firstStationId());
        assertEquals("D", cToD.secondStationId());
        assertEquals(List.of(
                new Point(40.71000, -73.99000),
                new Point(40.70500, -73.99200),
                new Point(40.70030, -74.00000)), cToD.points());
    }

    @Test
    void simplificationKeepsEndsDropsNearStraightPointsAndKeepsRealBends() {
        Point start = new Point(40.70000, -74.00000);
        // About 0.8 m east of the line from start to realBend (under 3 m -> dropped).
        Point tinyWiggle = new Point(40.70300, -73.99974);
        // About 42 m east of the straight start-to-end line (over 3 m -> kept).
        Point realBend = new Point(40.70600, -73.99950);
        // Exactly collinear between realBend and end -> dropped.
        Point onStraightSegment = new Point(40.70800, -73.99975);
        Point end = new Point(40.71000, -74.00000);

        List<Point> simplified = TrackCurves.simplify(
                List.of(start, tinyWiggle, realBend, onStraightSegment, end),
                TrackCurves.SIMPLIFY_TOLERANCE_METERS);

        assertEquals(List.of(start, realBend, end), simplified);
    }

    @Test
    void simplificationOfStraightLineAlwaysKeepsBothEnds() {
        Point start = new Point(40.70000, -74.00000);
        Point middle = new Point(40.70500, -74.00000);
        Point end = new Point(40.71000, -74.00000);

        assertEquals(List.of(start, end), TrackCurves.simplify(List.of(start, middle, end), 3.0));
        assertEquals(List.of(start, end), TrackCurves.simplify(List.of(start, end), 3.0));
    }

    @Test
    void deduplicatesUnorderedPairsByMostTripsAndOrientsToSouthboundLineOrder() throws Exception {
        // Two trips run northbound (B -> A) on NORTH_SHAPE (bulges east),
        // and one trip runs southbound (A -> B) on SOUTH_SHAPE (bulges west).
        // The northbound pattern has more trips so its shape wins,
        // and the result is reversed into /api/lines southbound order (A -> B).
        Map<String, String> files = baseFiles(
                """
                stop_id,stop_name,stop_lat,stop_lon,location_type,parent_station
                A,Station A,40.71000,-74.00000,1,
                AN,Station A,40.71000,-74.00000,,A
                AS,Station A,40.71000,-74.00000,,A
                B,Station B,40.70000,-74.00000,1,
                BN,Station B,40.70000,-74.00000,,B
                BS,Station B,40.70000,-74.00000,,B
                C,Station C,40.69000,-74.00000,1,
                CS,Station C,40.69000,-74.00000,,C
                """,
                """
                route_id,trip_id,service_id,trip_headsign,direction_id,shape_id
                1,N1,Weekday,Uptown,0,NORTH_SHAPE
                1,N2,Weekday,Uptown,0,NORTH_SHAPE
                1,S1,Weekday,Downtown,1,SOUTH_SHAPE
                1,NO_SHAPE,Weekday,Downtown,1,
                """,
                """
                trip_id,stop_id,arrival_time,departure_time,stop_sequence
                N1,BN,08:00:00,08:00:00,1
                N1,AN,08:02:00,08:02:00,2
                N2,BN,08:10:00,08:10:00,1
                N2,AN,08:12:00,08:12:00,2
                S1,AS,08:00:00,08:00:00,1
                S1,BS,08:02:00,08:02:00,2
                NO_SHAPE,BS,08:00:00,08:00:00,1
                NO_SHAPE,CS,08:02:00,08:02:00,2
                """,
                """
                shape_id,shape_pt_sequence,shape_pt_lat,shape_pt_lon
                NORTH_SHAPE,0,40.70000,-74.00000
                NORTH_SHAPE,1,40.70300,-73.99800
                NORTH_SHAPE,2,40.70700,-73.99700
                NORTH_SHAPE,3,40.71000,-74.00000
                SOUTH_SHAPE,0,40.71000,-74.00000
                SOUTH_SHAPE,1,40.70500,-74.00300
                SOUTH_SHAPE,2,40.70000,-74.00000
                """);

        Schedule schedule = parse(files, "A", "B", "C");
        List<TrackCurve> curves = schedule.trackCurves();

        // Only (A, B) has a shape; (B, C) has no shape and is omitted.
        assertEquals(1, curves.size());
        TrackCurve curve = curves.get(0);
        assertEquals("A", curve.firstStationId());
        assertEquals("B", curve.secondStationId());
        // Interior points come from NORTH_SHAPE, reversed so the curve runs A -> B.
        assertEquals(List.of(
                new Point(40.71000, -74.00000),
                new Point(40.70700, -73.99700),
                new Point(40.70300, -73.99800),
                new Point(40.70000, -74.00000)), curve.points());
    }

    private Map<String, String> baseFiles(String stops, String trips, String stopTimes, String shapes) {
        Map<String, String> files = TestScheduleZip.validFiles();
        files.put("stops.txt", stops);
        files.put("trips.txt", trips);
        files.put("stop_times.txt", stopTimes);
        files.put("shapes.txt", shapes);
        files.put("transfers.txt", "from_stop_id,to_stop_id,transfer_type,min_transfer_time\n");
        return files;
    }

    private Schedule parse(Map<String, String> files, String... stationIds) throws Exception {
        Path zip = TestScheduleZip.write(tempFolder.resolve("tracks-" + System.nanoTime() + ".zip"), files);
        StringBuilder stations = new StringBuilder("GTFS Stop ID,Complex ID,Stop Name,North Direction Label,South Direction Label\n");
        for (String stationId : stationIds) {
            stations.append(stationId).append(',').append(stationId).append(",Station,North,South\n");
        }
        Path stationsFile = Files.writeString(tempFolder.resolve("stations-" + System.nanoTime() + ".csv"), stations.toString());
        return ScheduleParser.parse(zip, stationsFile);
    }
}
