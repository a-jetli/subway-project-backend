package io.github.ajetli.subway.schedule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScheduleParserTest {

    @TempDir
    Path tempFolder;

    @Test
    void readsEveryFileInTheZip() throws Exception {
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), TestScheduleZip.validFiles());

        Schedule schedule = ScheduleParser.parse(zip);

        assertEquals(4, schedule.stopCount());
        assertEquals(1, schedule.routeCount());
        assertEquals(1, schedule.tripCount());
        assertEquals(2, schedule.stopTimeCount());
        assertEquals(1, schedule.calendarCount());
        assertEquals(1, schedule.serviceChangeCount());
        assertEquals(1, schedule.transferCount());
    }

    @Test
    void linksPlatformsToTheirStation() throws Exception {
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), TestScheduleZip.validFiles());

        Schedule schedule = ScheduleParser.parse(zip);
        Stop station = schedule.findStop("101").orElseThrow();
        Stop southboundPlatform = schedule.findStop("101S").orElseThrow();

        assertTrue(station.isStation());
        assertFalse(southboundPlatform.isStation());
        assertEquals("101", southboundPlatform.parentStationId());
    }

    @Test
    void readsTripDirectionFromMtaDirectionId() throws Exception {
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), TestScheduleZip.validFiles());

        Schedule schedule = ScheduleParser.parse(zip);
        Trip trip = schedule.findTrip("LATE_NIGHT_1..S03R").orElseThrow();

        assertEquals(Direction.SOUTH, trip.direction());
    }

    @Test
    void returnsStopTimesInStopOrderWithTimesPastMidnight() throws Exception {
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), TestScheduleZip.validFiles());

        Schedule schedule = ScheduleParser.parse(zip);
        List<StopTime> stopTimes = schedule.stopTimesForTrip("LATE_NIGHT_1..S03R");

        StopTime firstStop = stopTimes.get(0);
        StopTime secondStop = stopTimes.get(1);
        assertEquals("101S", firstStop.stopId());
        assertEquals(23 * 3600 + 59 * 60, firstStop.arrivalSecondsAfterMidnight());
        assertEquals("103S", secondStop.stopId());
        assertEquals(24 * 3600 + 60 + 30, secondStop.arrivalSecondsAfterMidnight());
    }

    @Test
    void rejectsAStopTimeAtAStopThatDoesNotExist() throws Exception {
        Map<String, String> files = TestScheduleZip.validFiles();
        files.put("stop_times.txt", """
                trip_id,stop_id,arrival_time,departure_time,stop_sequence
                LATE_NIGHT_1..S03R,999S,23:59:00,23:59:00,1
                """);
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), files);

        assertThrows(MalformedScheduleException.class, () -> ScheduleParser.parse(zip));
    }

    @Test
    void rejectsAZipWithAMissingFile() throws Exception {
        Map<String, String> files = TestScheduleZip.validFiles();
        files.remove("trips.txt");
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), files);

        assertThrows(MalformedScheduleException.class, () -> ScheduleParser.parse(zip));
    }
}
