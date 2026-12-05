package io.github.ajetli.subway.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ajetli.subway.alerts.ClosedTrack;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ScheduleParser;
import io.github.ajetli.subway.schedule.StationGroups;
import io.github.ajetli.subway.schedule.TestScheduleZip;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TripSearchTest {

    // 8:00 AM Monday Nov 23 2026 in New York (EST, UTC-5).
    private static final Instant MONDAY_8_AM = Instant.parse("2026-11-23T13:00:00Z");

    @TempDir
    Path tempFolder;

    private TripSearch tripSearch;

    @BeforeEach
    void setUp() throws Exception {
        Schedule schedule = pennStationNetwork();
        tripSearch = new TripSearch(schedule);
    }

    @Test
    void groupStartPicksWhicheverMemberComplexArrivesEarlier() throws Exception {
        // From complex 164 (A train): leaves 08:05, arrives 611 at 08:25.
        // From complex 318 (1 train): leaves 08:05, arrives 611 at 08:12 (faster).
        ApiJson.TripPlan plan = tripSearch.plan("164+318", "611", MONDAY_8_AM, ClosedTrack.NONE);

        assertEquals(1, plan.journeys().size());
        ApiJson.Journey journey = plan.journeys().get(0);
        assertEquals(Instant.parse("2026-11-23T13:12:00Z"), journey.arrival());
        ApiJson.Leg firstLeg = journey.legs().get(0);
        assertEquals("1", firstLeg.routeId());
        assertEquals("128", firstLeg.from().stationId());
        assertEquals("318", firstLeg.from().complexId());
        assertEquals("127", firstLeg.to().stationId());
        assertEquals("611", firstLeg.to().complexId());
    }

    @Test
    void groupedComplexIdAloneStartsOnlyFromThatComplex() throws Exception {
        // Asking for 164 alone must not board the faster 1 train at 318.
        ApiJson.TripPlan plan = tripSearch.plan("164", "611", MONDAY_8_AM, ClosedTrack.NONE);

        assertEquals(1, plan.journeys().size());
        ApiJson.Journey journey = plan.journeys().get(0);
        assertEquals(Instant.parse("2026-11-23T13:25:00Z"), journey.arrival());
        ApiJson.Leg firstLeg = journey.legs().get(0);
        assertEquals("A", firstLeg.routeId());
        assertEquals("A28", firstLeg.from().stationId());
        assertEquals("164", firstLeg.from().complexId());
    }

    @Test
    void groupIdWorksInAnyOrder() throws Exception {
        ApiJson.TripPlan canonical = tripSearch.plan("164+318", "611", MONDAY_8_AM, ClosedTrack.NONE);
        ApiJson.TripPlan reversed = tripSearch.plan("318+164", "611", MONDAY_8_AM, ClosedTrack.NONE);

        assertEquals(canonical, reversed);
    }

    @Test
    void groupDestinationPicksWhicheverMemberComplexArrivesEarlier() throws Exception {
        // Returning from 611: 1 train arrives at 318 at 08:18; A train arrives at 164 at 08:30.
        ApiJson.TripPlan plan = tripSearch.plan("611", "318+164", MONDAY_8_AM, ClosedTrack.NONE);

        assertEquals(1, plan.journeys().size());
        ApiJson.Journey journey = plan.journeys().get(0);
        assertEquals(Instant.parse("2026-11-23T13:18:00Z"), journey.arrival());
        ApiJson.Leg leg = journey.legs().get(0);
        assertEquals("128", leg.to().stationId());
        assertEquals("318", leg.to().complexId());
    }

    @Test
    void unknownGroupIdIsRejectedWith400() {
        for (String badGroupId : List.of("164+611", "164+999", "164+164", "164+", "+318", "+")) {
            BadRequestException error = assertThrows(BadRequestException.class,
                    () -> tripSearch.plan(badGroupId, "611", MONDAY_8_AM, ClosedTrack.NONE),
                    badGroupId);
            assertTrue(error.getMessage().toLowerCase().contains("no station"), badGroupId + ": " + error.getMessage());
        }
    }

    @Test
    void overlappingEndsAreRefusedAsSameStation() {
        List<List<String>> overlappingPairs = List.of(
                List.of("318", "164+318"),
                List.of("164+318", "164"),
                List.of("164+318", "318+164"));

        for (List<String> pair : overlappingPairs) {
            BadRequestException error = assertThrows(BadRequestException.class,
                    () -> tripSearch.plan(pair.get(0), pair.get(1), MONDAY_8_AM, ClosedTrack.NONE),
                    pair.toString());
            assertEquals("from and to are the same station.", error.getMessage());
        }
    }

    @Test
    void closeEnoughToWalkChecksEveryMemberComplex() {
        // Place is right next to 318 (40.7504,-73.9911) and about 1,050 m away from 164 (placed at 40.7580,-74.0000).
        // Going to 164+318 must still be refused as close enough to walk because 318 is within 800 m.
        BadRequestException error = assertThrows(BadRequestException.class,
                () -> tripSearch.plan("40.7504,-73.9911", "164+318", MONDAY_8_AM, ClosedTrack.NONE));

        assertEquals("from and to are close enough to walk.", error.getMessage());
    }

    /**
     * Three complexes: 164 (A28, A train) and 318 (128, 1 train) are grouped as 164+318.
     * Complex 611 (127 and A27) is the other end. The 1 train from 318 is faster than the A train from 164.
     * A28 is placed ~1 km north-west of 128 so the walking test can stand next to 318 while over 800 m from 164.
     */
    private Schedule pennStationNetwork() throws Exception {
        Map<String, String> files = TestScheduleZip.validFiles();
        files.put("stops.txt", """
                stop_id,stop_name,stop_lat,stop_lon,location_type,parent_station
                A28,34 St-Penn Station,40.7580,-74.0000,1,
                A28N,34 St-Penn Station,40.7580,-74.0000,,A28
                A28S,34 St-Penn Station,40.7580,-74.0000,,A28
                128,34 St-Penn Station,40.7504,-73.9911,1,
                128N,34 St-Penn Station,40.7504,-73.9911,,128
                128S,34 St-Penn Station,40.7504,-73.9911,,128
                A27,42 St-Port Authority,40.7700,-73.9900,1,
                A27N,42 St-Port Authority,40.7700,-73.9900,,A27
                A27S,42 St-Port Authority,40.7700,-73.9900,,A27
                127,Times Sq-42 St,40.7700,-73.9875,1,
                127N,Times Sq-42 St,40.7700,-73.9875,,127
                127S,Times Sq-42 St,40.7700,-73.9875,,127
                """);
        files.put("routes.txt", """
                route_id,route_short_name,route_long_name,route_color,route_text_color
                1,1,Broadway - 7 Avenue Local,D82233,FFFFFF
                A,A,8 Avenue Express,0039A6,FFFFFF
                """);
        files.put("trips.txt", """
                route_id,trip_id,service_id,trip_headsign,direction_id,shape_id
                A,SLOW_A_NORTH,Weekday,Inwood,0,
                1,FAST_1_NORTH,Weekday,Van Cortlandt,0,
                A,SLOW_A_SOUTH,Weekday,Far Rockaway,1,
                1,FAST_1_SOUTH,Weekday,South Ferry,1,
                """);
        files.put("stop_times.txt", """
                trip_id,stop_id,arrival_time,departure_time,stop_sequence
                SLOW_A_NORTH,A28N,08:05:00,08:05:00,1
                SLOW_A_NORTH,A27N,08:25:00,08:25:00,2
                FAST_1_NORTH,128N,08:05:00,08:05:00,1
                FAST_1_NORTH,127N,08:12:00,08:12:00,2
                SLOW_A_SOUTH,A27S,08:05:00,08:05:00,1
                SLOW_A_SOUTH,A28S,08:30:00,08:30:00,2
                FAST_1_SOUTH,127S,08:05:00,08:05:00,1
                FAST_1_SOUTH,128S,08:18:00,08:18:00,2
                """);
        files.put("transfers.txt", "from_stop_id,to_stop_id,transfer_type,min_transfer_time\n");
        files.put("shapes.txt", "shape_id,shape_pt_sequence,shape_pt_lat,shape_pt_lon\n");
        Path zip = TestScheduleZip.write(tempFolder.resolve("penn.zip"), files);
        Path stations = Files.writeString(tempFolder.resolve("penn-stations.csv"), """
                GTFS Stop ID,Complex ID,North Direction Label,South Direction Label
                A28,164,Uptown,Downtown
                128,318,Uptown,Downtown
                A27,611,Uptown,Downtown
                127,611,Uptown,Downtown
                """);
        return ScheduleParser.parse(zip, stations, StationGroups.parse("164 318"));
    }
}
