package io.github.ajetli.subway.api;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ScheduleParser;
import io.github.ajetli.subway.schedule.TestScheduleZip;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LinePathsTest {

    @TempDir
    Path tempFolder;

    private Map<String, String> files;

    @BeforeEach
    void prepareScheduleFiles() {
        files = TestScheduleZip.validFiles();
        files.put("routes.txt", """
                route_id,route_short_name,route_long_name,route_color,route_text_color
                Z,Z,No trips,FFFFFF,000000
                A,A,Test line,FFFFFF,000000
                """);
        files.put("trips.txt", "route_id,trip_id,service_id,trip_headsign,direction_id\n");
        files.put("stop_times.txt", "trip_id,stop_id,arrival_time,departure_time,stop_sequence\n");
        StringBuilder stops = new StringBuilder("stop_id,stop_name,stop_lat,stop_lon,location_type,parent_station\n");
        for (String stationId : List.of("101", "102", "103", "104", "105")) {
            stops.append(stationId).append(",Station,40,-74,1,\n");
            stops.append(stationId).append("N,Station,40,-74,,").append(stationId).append('\n');
            stops.append(stationId).append("S,Station,40,-74,,").append(stationId).append('\n');
        }
        files.put("stops.txt", stops.toString());
        files.put("calendar.txt", files.get("calendar.txt") + "Weekend,0,0,0,0,0,1,1,20261101,20270515\n");
    }

    @Test
    void reversedNorthTripMergesWithItsSouthTwinAndOtherServiceDays() throws Exception {
        addTrip("south", "Weekday", "1", "101S", "102S", "103S", "104S");
        addTrip("north", "Weekday", "0", "104N", "103N", "102N", "101N");
        addTrip("weekend", "Weekend", "1", "101S", "102S", "103S", "104S");

        assertEquals(List.of(List.of("101", "102", "103", "104")), lines().get(0).paths());
    }

    @Test
    void dropsContiguousShortTurnsButKeepsExpressPatternsAndBranches() throws Exception {
        addTrip("local", "Weekday", "1", "101S", "102S", "103S", "104S");
        addTrip("short-turn", "Weekday", "1", "102S", "103S");
        addTrip("prefix", "Weekday", "1", "101S", "102S");
        addTrip("suffix", "Weekday", "1", "103S", "104S");
        addTrip("express", "Weekday", "1", "101S", "103S", "104S");
        addTrip("branch", "Weekend", "1", "101S", "102S", "105S");

        assertEquals(List.of(
                List.of("101", "102", "103", "104"),
                List.of("101", "102", "105"),
                List.of("101", "103", "104")), lines().get(0).paths());
    }

    @Test
    void sortsRoutesAndIncludesRoutesWithNoTrips() throws Exception {
        addTrip("south", "Weekday", "1", "101S", "103S");

        assertEquals(List.of(
                new ApiJson.Line("A", List.of(List.of("101", "103"))),
                new ApiJson.Line("Z", List.of())), lines());
    }

    private void addTrip(String tripId, String serviceId, String directionId, String... stopIds) {
        files.put("trips.txt", files.get("trips.txt")
                + "A," + tripId + "," + serviceId + ",Test," + directionId + "\n");
        StringBuilder stopTimes = new StringBuilder(files.get("stop_times.txt"));
        for (int index = stopIds.length - 1; index >= 0; index--) {
            stopTimes.append(tripId).append(',').append(stopIds[index])
                    .append(",08:00:00,08:00:00,").append(index + 1).append('\n');
        }
        files.put("stop_times.txt", stopTimes.toString());
    }

    private List<ApiJson.Line> lines() throws Exception {
        Path zip = TestScheduleZip.write(tempFolder.resolve("lines.zip"), files);
        Path stationsFile = Files.writeString(tempFolder.resolve("stations.csv"), TestScheduleZip.STATIONS_CSV + """
                102,102,Station,North,South
                104,104,Station,North,South
                105,105,Station,North,South
                """);
        Schedule schedule = ScheduleParser.parse(zip, stationsFile);
        return ApiResponses.lines(schedule);
    }
}
