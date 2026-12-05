package io.github.ajetli.subway.schedule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StationGroupsTest {

    @TempDir
    Path tempFolder;

    @Test
    void skipsBlankLinesAndCommentsAndSortsEachGroup() {
        String text = """
                # Top comment

                  # Indented comment
                318 164 # 34 St-Penn Station
                30 2 100 # three complexes, plain string order
                """;

        StationGroups groups = StationGroups.parse(text);

        assertEquals(2, groups.groups().size());
        assertEquals(List.of("164", "318"), groups.groups().get(0));
        assertEquals(List.of("100", "2", "30"), groups.groups().get(1));
    }

    @Test
    void loadsCuratedStationGroupsResource() {
        StationGroups groups = StationGroups.loadDefault();

        // The list grows by hand, so check only that it parses and holds Penn Station.
        assertTrue(groups.groups().contains(List.of("164", "318")));
    }

    @Test
    void rejectsAComplexInTwoGroups() {
        String text = """
                164 318
                318 611
                """;

        assertThrows(IllegalArgumentException.class, () -> StationGroups.parse(text));
    }

    @Test
    void rejectsDuplicateComplexOnSameLineOrSingleComplexGroup() {
        assertThrows(IllegalArgumentException.class, () -> StationGroups.parse("164 164"));
        assertThrows(IllegalArgumentException.class, () -> StationGroups.parse("164 # only one"));
    }

    @Test
    void groupIdEqualsComplexIdWhenUngroupedAndSortedPlusJoinedWhenGrouped() throws Exception {
        Schedule schedule = threeComplexSchedule(StationGroups.parse("""
                318 164 # Penn Station
                """));

        assertEquals("164+318", schedule.groupIdOf("164"));
        assertEquals("164+318", schedule.groupIdOf("318"));
        assertEquals("611", schedule.groupIdOf("611"));

        Optional<List<StationComplex>> byCanonicalOrder = schedule.findGroup("164+318");
        Optional<List<StationComplex>> byReversedOrder = schedule.findGroup("318+164");
        assertTrue(byCanonicalOrder.isPresent());
        assertEquals(byCanonicalOrder, byReversedOrder);
        assertEquals(2, byCanonicalOrder.get().size());
        assertEquals("164", byCanonicalOrder.get().get(0).complexId());
        assertEquals("318", byCanonicalOrder.get().get(1).complexId());
        assertTrue(schedule.findGroup("164+611").isEmpty());
        assertTrue(schedule.findGroup("164").isEmpty());
    }

    @Test
    void groupIdSortsInPlainStringOrder() throws Exception {
        Map<String, String> files = TestScheduleZip.validFiles();
        Path zip = TestScheduleZip.write(tempFolder.resolve("string-order.zip"), files);
        Path stations = Files.writeString(tempFolder.resolve("stations-order.csv"), """
                GTFS Stop ID,Complex ID,North Direction Label,South Direction Label
                101,20,North,South
                103,100,North,South
                """);

        Schedule schedule = ScheduleParser.parse(zip, stations, StationGroups.parse("20 100"));

        assertEquals("100+20", schedule.groupIdOf("20"));
        assertEquals("100+20", schedule.groupIdOf("100"));
        assertTrue(schedule.findGroup("20+100").isPresent());
    }

    @Test
    void skipsGroupWithUnknownComplexIdAndLogsWarning() throws Exception {
        StationGroups groups = StationGroups.parse("""
                164 999 # 999 is not in the schedule
                """);

        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream originalErr = System.err;
        Schedule schedule;
        try (PrintStream capturedErr = new PrintStream(errBytes, true, StandardCharsets.UTF_8)) {
            System.setErr(capturedErr);
            schedule = threeComplexSchedule(groups);
        } finally {
            System.setErr(originalErr);
        }

        assertEquals("164", schedule.groupIdOf("164"));
        assertTrue(schedule.findGroup("164+999").isEmpty());
        String warning = errBytes.toString(StandardCharsets.UTF_8);
        assertTrue(warning.contains("164+999"));
        assertTrue(warning.contains("999"));
    }

    private Schedule threeComplexSchedule(StationGroups groups) throws Exception {
        Map<String, String> files = TestScheduleZip.validFiles();
        files.put("stops.txt", """
                stop_id,stop_name,stop_lat,stop_lon,location_type,parent_station
                A28,34 St-Penn Station,40.752287,-73.993391,1,
                A28S,34 St-Penn Station,40.752287,-73.993391,,A28
                128,34 St-Penn Station,40.750373,-73.991057,1,
                128S,34 St-Penn Station,40.750373,-73.991057,,128
                127,Times Sq-42 St,40.75529,-73.987495,1,
                127S,Times Sq-42 St,40.75529,-73.987495,,127
                """);
        files.put("stop_times.txt", """
                trip_id,stop_id,arrival_time,departure_time,stop_sequence
                LATE_NIGHT_1..S03R,128S,08:00:00,08:00:00,1
                LATE_NIGHT_1..S03R,127S,08:05:00,08:05:00,2
                """);
        files.put("transfers.txt", "from_stop_id,to_stop_id,transfer_type,min_transfer_time\n");
        files.put("shapes.txt", "shape_id,shape_pt_sequence,shape_pt_lat,shape_pt_lon\n");
        Path zip = TestScheduleZip.write(tempFolder.resolve("three-complex.zip"), files);
        Path stations = Files.writeString(tempFolder.resolve("three-complex.csv"), """
                GTFS Stop ID,Complex ID,North Direction Label,South Direction Label
                A28,164,Uptown,Downtown
                128,318,Uptown,Downtown
                127,611,Uptown,Downtown
                """);
        return ScheduleParser.parse(zip, stations, groups);
    }
}
