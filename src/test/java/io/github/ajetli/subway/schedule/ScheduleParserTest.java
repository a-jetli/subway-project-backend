package io.github.ajetli.subway.schedule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScheduleParserTest {

    @TempDir
    Path tempFolder;

    @Test
    void readsEveryFileInTheZip() throws Exception {
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), TestScheduleZip.validFiles());

        Schedule schedule = ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder));

        assertEquals(4, schedule.stopCount());
        assertEquals(1, schedule.routeCount());
        assertEquals(1, schedule.tripCount());
        assertEquals(2, schedule.stopTimeCount());
        assertEquals(1, schedule.calendarCount());
        assertEquals(1, schedule.serviceChangeCount());
        assertEquals(1, schedule.transferCount());
        assertEquals(1, schedule.shapeCount());
        assertEquals(5, schedule.shapePointCount());
    }

    @Test
    void linksPlatformsToTheirStation() throws Exception {
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), TestScheduleZip.validFiles());

        Schedule schedule = ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder));
        Stop station = schedule.findStop("101").orElseThrow();
        Stop southboundPlatform = schedule.findStop("101S").orElseThrow();

        assertTrue(station.isStation());
        assertFalse(southboundPlatform.isStation());
        assertEquals("101", southboundPlatform.parentStationId());
    }

    @Test
    void readsTripDirectionFromMtaDirectionId() throws Exception {
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), TestScheduleZip.validFiles());

        Schedule schedule = ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder));
        Trip trip = schedule.findTrip("LATE_NIGHT_1..S03R").orElseThrow();

        assertEquals(Direction.SOUTH, trip.direction());
        assertEquals("1..S03R", trip.shapeId());
    }

    @Test
    void returnsShapePointsInSequenceOrderAndAllowsEmptyTripShapeId() throws Exception {
        Map<String, String> files = TestScheduleZip.validFiles();
        files.put("trips.txt", files.get("trips.txt") + "1,NO_SHAPE_TRIP,Weekday,South Ferry,1,\n");
        Path zip = TestScheduleZip.write(tempFolder.resolve("shapes-order.zip"), files);

        Schedule schedule = ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder));
        List<ShapePoint> points = schedule.shapePoints("1..S03R");

        assertEquals(5, points.size());
        assertEquals(0, points.get(0).sequence());
        assertEquals(4, points.get(4).sequence());
        assertEquals(null, schedule.findTrip("NO_SHAPE_TRIP").orElseThrow().shapeId());
    }

    @Test
    void returnsStopTimesInStopOrderWithTimesPastMidnight() throws Exception {
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), TestScheduleZip.validFiles());

        Schedule schedule = ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder));
        List<StopTime> stopTimes = schedule.stopTimesForTrip("LATE_NIGHT_1..S03R");

        StopTime firstStop = stopTimes.get(0);
        StopTime secondStop = stopTimes.get(1);
        assertEquals("101S", firstStop.stopId());
        assertEquals(23 * 3600 + 59 * 60, firstStop.arrivalSecondsAfterMidnight());
        assertEquals("103S", secondStop.stopId());
        assertEquals(24 * 3600 + 60 + 30, secondStop.arrivalSecondsAfterMidnight());
    }

    @Test
    void readsComplexesAndSignLabelsFromTheStationsFile() throws Exception {
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), TestScheduleZip.validFiles());

        Schedule schedule = ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder));
        StationComplex complex = schedule.findComplex("293").orElseThrow();

        assertEquals(2, schedule.complexCount());
        assertEquals("Van Cortlandt Park-242 St", complex.name());
        assertEquals(List.of("101"), complex.stationIds());
        assertEquals("293", schedule.complexIdOf("101"));
        assertEquals("Manhattan", schedule.directionLabel("101", Direction.SOUTH).orElseThrow());
        assertEquals("Last Stop", schedule.directionLabel("101", Direction.NORTH).orElseThrow());
        assertEquals(Set.of("1"), schedule.routeIdsAt("101"));
    }

    @Test
    void aStationMissingFromTheStationsFileIsItsOwnComplexAndLogsAWarning() throws Exception {
        Map<String, String> files = TestScheduleZip.validFiles();
        files.put("stops.txt", files.get("stops.txt") + """
                293,Extra Station,40.88,-73.90,1,
                293S,Extra Station,40.88,-73.90,,293
                """);
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), files);
        Path onlyOneStation = Files.writeString(tempFolder.resolve("one.csv"), """
                GTFS Stop ID,Complex ID,North Direction Label,South Direction Label
                101,293,Last Stop,Manhattan
                """);

        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream originalErr = System.err;
        Schedule schedule;
        try (PrintStream capturedErr = new PrintStream(errBytes, true, StandardCharsets.UTF_8)) {
            System.setErr(capturedErr);
            schedule = ScheduleParser.parse(zip, onlyOneStation);
        } finally {
            System.setErr(originalErr);
        }

        assertEquals("unlisted-103", schedule.complexIdOf("103"));
        assertEquals("unlisted-293", schedule.complexIdOf("293"));
        assertEquals(List.of("101"), schedule.findComplex("293").orElseThrow().stationIds());
        assertEquals(List.of("293"), schedule.findComplex("unlisted-293").orElseThrow().stationIds());
        assertTrue(schedule.directionLabel("103", Direction.SOUTH).isEmpty());
        String warning = errBytes.toString(StandardCharsets.UTF_8);
        assertTrue(warning.contains("103"));
        assertTrue(warning.contains("293"));
    }

    @Test
    void knowsWhichDaysAServiceRuns() throws Exception {
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), TestScheduleZip.validFiles());

        Schedule schedule = ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder));
        LocalDate monday = LocalDate.of(2026, 11, 23);
        LocalDate saturday = LocalDate.of(2026, 11, 28);
        LocalDate thanksgivingRemovedInCalendarDates = LocalDate.of(2026, 11, 26);
        LocalDate afterCalendarEnds = LocalDate.of(2027, 5, 17);

        assertTrue(schedule.runsOn("Weekday", monday));
        assertFalse(schedule.runsOn("Weekday", saturday));
        assertFalse(schedule.runsOn("Weekday", thanksgivingRemovedInCalendarDates));
        assertFalse(schedule.runsOn("Weekday", afterCalendarEnds));
        assertFalse(schedule.runsOn("NoSuchService", monday));
    }

    @Test
    void rejectsAStopTimeAtAStopThatDoesNotExist() throws Exception {
        Map<String, String> files = TestScheduleZip.validFiles();
        files.put("stop_times.txt", """
                trip_id,stop_id,arrival_time,departure_time,stop_sequence
                LATE_NIGHT_1..S03R,999S,23:59:00,23:59:00,1
                """);
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), files);

        assertThrows(MalformedScheduleException.class, () -> ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder)));
    }

    @Test
    void rejectsAZipWithAMissingFile() throws Exception {
        Map<String, String> files = TestScheduleZip.validFiles();
        files.remove("trips.txt");
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), files);

        assertThrows(MalformedScheduleException.class, () -> ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder)));
    }

    @Test
    void rejectsOutOfRangeNegativeOrMalformedStopTimes() throws Exception {
        for (String badTime : List.of("08:99:00", "08:60:00", "08:00:60", "-1:00:00", "08:-1:00", "08:00:-1", "08:00:00:")) {
            Map<String, String> files = TestScheduleZip.validFiles();
            files.put("stop_times.txt", """
                    trip_id,stop_id,arrival_time,departure_time,stop_sequence
                    LATE_NIGHT_1..S03R,101S,%s,%s,1
                    """.formatted(badTime, badTime));
            Path zip = TestScheduleZip.write(tempFolder.resolve("bad-time-" + System.nanoTime() + ".zip"), files);

            assertThrows(MalformedScheduleException.class,
                    () -> ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder)),
                    "expected rejection for time " + badTime);
        }
    }

    @Test
    void rejectsNegativeMinTransferTime() throws Exception {
        Map<String, String> files = TestScheduleZip.validFiles();
        files.put("transfers.txt", """
                from_stop_id,to_stop_id,transfer_type,min_transfer_time
                101,103,2,-10
                """);
        Path zip = TestScheduleZip.write(tempFolder.resolve("negative-transfer.zip"), files);

        assertThrows(MalformedScheduleException.class,
                () -> ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder)));
    }
}
