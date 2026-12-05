package io.github.ajetli.subway.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ajetli.subway.alerts.ClosedTrack;
import io.github.ajetli.subway.alerts.ClosedTrackParser;
import io.github.ajetli.subway.schedule.ScheduleParser;
import io.github.ajetli.subway.schedule.TestScheduleZip;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 101, 103 and 104 in a row on Monday Nov 23 2026. The 1 runs 101 to 103 at 8:00, 8:20 and 11:40 (10 minutes each).
 * The 2 runs 103 to 104 at 8:40 and 12:00. A slow G runs 101 to 104 directly, leaving 8:05 and arriving 9:30.
 */
class TripPlannerTest {

    private static final Instant SEVEN_55 = Instant.parse("2026-11-23T12:55:00Z");

    @TempDir
    Path folder;

    @Test
    void leavesAsLateAsItCanAndStillArriveAtTheSameTime() throws Exception {
        Journey fastest = fastest(plan(SEVEN_55, ClosedTrack.NONE));

        // The 8:20 still makes the 8:40, so there's no reason to take the 8:00 and wait 30 minutes.
        assertEquals(Instant.parse("2026-11-23T13:45:00Z"), fastest.arrival());
        assertEquals(Instant.parse("2026-11-23T13:20:00Z"), fastest.departure());
    }

    @Test
    void keepsThreeSpareMinutesAtAChange() throws Exception {
        // This 1 arrives 8:38, two minutes before the 8:40. Legal, but too tight to choose on purpose.
        TripPlanner planner = planner("1,TIGHT_1..S,Weekday,End,1,\n", "TIGHT_1..S,101S,08:28:00,08:28:00,1\nTIGHT_1..S,103S,08:38:00,08:38:00,2\n");

        Journey fastest = fastest(planner.plan(TripEnd.stations(Set.of("101")), TripEnd.stations(Set.of("104")), SEVEN_55, ClosedTrack.NONE));

        assertEquals(Instant.parse("2026-11-23T13:20:00Z"), fastest.departure());
    }

    @Test
    void saysWhenTheNextTrainIsHoursAway() throws Exception {
        Instant ten = Instant.parse("2026-11-23T15:00:00Z");

        Journey fastest = fastest(plan(ten, ClosedTrack.NONE));

        // Nothing until the 11:40, so the wait is before leaving and not on a platform.
        assertEquals(Instant.parse("2026-11-23T16:40:00Z"), fastest.departure());
        assertEquals(Duration.ofMinutes(100), fastest.longestWait().length());
        assertEquals("Van Cortlandt Park-242 St", fastest.longestWait().stationName());
    }

    @Test
    void forcesAnotherWayWhenALineIsClosed() throws Exception {
        TripPlan plan = plan(SEVEN_55, closed("Suspended", "2", "The 2 is suspended"));

        assertEquals(1, plan.journeys().size());
        assertEquals("G", plan.journeys().get(0).legs().get(0).routeId());
        assertEquals(java.util.List.of("The 2 is suspended"), plan.closuresAvoided());
    }

    @Test
    void aClosureElsewhereChangesNothingAndIsNotMentioned() throws Exception {
        TripPlan plan = plan(SEVEN_55, closed("Suspended", "Q", "The Q is suspended"));

        assertEquals(Instant.parse("2026-11-23T13:45:00Z"), fastest(plan).arrival());
        assertTrue(plan.closuresAvoided().isEmpty());
    }

    @Test
    void whenEveryWayIsClosedThereIsNoJourneyButThereIsAReason() throws Exception {
        TripPlan plan = new TripPlanner(network("", "", false)).plan(TripEnd.stations(Set.of("101")), TripEnd.stations(Set.of("104")), SEVEN_55,
                closed("Suspended", "2", "The 2 is suspended"));

        assertTrue(plan.journeys().isEmpty());
        assertEquals(java.util.List.of("The 2 is suspended"), plan.closuresAvoided());
    }

    @Test
    void givesTheReasonEvenWhenTheTimetableAlreadyDroppedTheTrains() throws Exception {
        // Nothing in the timetable leaves 104, so no journey touches the closure. It's still why there's no way.
        TripPlan plan = new TripPlanner(network("", "", false)).plan(TripEnd.stations(Set.of("104")), TripEnd.stations(Set.of("101")), SEVEN_55,
                closedAt("2", "104", "No 2 at 231 St"));

        assertTrue(plan.journeys().isEmpty());
        assertEquals(java.util.List.of("No 2 at 231 St"), plan.closuresAvoided());
    }

    @Test
    void givesTheReasonForAWholeLineSuspensionWithNoStopsListedWhenNoTrainLeaves() throws Exception {
        TripPlanner planner = new TripPlanner(network("", "", false));

        TripPlan suspendedLine = planner.plan(TripEnd.stations(Set.of("104")), TripEnd.stations(Set.of("101")), SEVEN_55,
                closed("Suspended", "2", "The 2 is suspended"));
        assertTrue(suspendedLine.journeys().isEmpty());
        assertEquals(java.util.List.of("The 2 is suspended"), suspendedLine.closuresAvoided());

        TripPlan unrelatedLine = planner.plan(TripEnd.stations(Set.of("104")), TripEnd.stations(Set.of("101")), SEVEN_55,
                closed("Suspended", "Q", "The Q is suspended"));
        assertTrue(unrelatedLine.journeys().isEmpty());
        assertTrue(unrelatedLine.closuresAvoided().isEmpty());
    }

    private static ClosedTrack closedAt(String routeId, String stationId, String text) throws Exception {
        return ClosedTrackParser.parse(("{\"entity\":[{\"alert\":{\"active_period\":[{\"start\":1}],\"informed_entity\":[{\"route_id\":\""
                + routeId + "\",\"stop_id\":\"" + stationId + "\"}],\"header_text\":{\"translation\":[{\"text\":\"" + text
                + "\",\"language\":\"en\"}]},\"transit_realtime.mercury_alert\":{\"alert_type\":\"Part Suspended\"}}}]}").getBytes());
    }

    @Test
    void aTrainThatWaitsOutAClosureCanBeTakenAfterItEnds() throws Exception {
        // The 2 is closed until 11 AM. The G still runs, but with the G gone the noon 2 is the first way there.
        long elevenAm = Instant.parse("2026-11-23T16:00:00Z").getEpochSecond();
        ClosedTrack untilEleven = ClosedTrackParser.parse(("{\"entity\":[{\"alert\":{\"active_period\":[{\"start\":1,\"end\":" + elevenAm
                + "}],\"informed_entity\":[{\"route_id\":\"2\"}],\"transit_realtime.mercury_alert\":{\"alert_type\":\"Suspended\"}}}]}").getBytes());

        TripPlan plan = new TripPlanner(network("", "", false)).plan(TripEnd.stations(Set.of("101")), TripEnd.stations(Set.of("104")), SEVEN_55, untilEleven);

        assertEquals(Instant.parse("2026-11-23T17:05:00Z"), fastest(plan).arrival());
    }

    private TripPlan plan(Instant departure, ClosedTrack closedTrack) throws Exception {
        return planner("", "").plan(TripEnd.stations(Set.of("101")), TripEnd.stations(Set.of("104")), departure, closedTrack);
    }

    private static Journey fastest(TripPlan plan) {
        return plan.journeys().get(plan.journeys().size() - 1);
    }

    private static ClosedTrack closed(String type, String routeId, String text) throws Exception {
        return ClosedTrackParser.parse(("{\"entity\":[{\"alert\":{\"active_period\":[{\"start\":1}],\"informed_entity\":[{\"route_id\":\""
                + routeId + "\"}],\"header_text\":{\"translation\":[{\"text\":\"" + text + "\",\"language\":\"en\"}]},"
                + "\"transit_realtime.mercury_alert\":{\"alert_type\":\"" + type + "\"}}}]}").getBytes());
    }

    private TripPlanner planner(String extraTrips, String extraTimes) throws Exception {
        return new TripPlanner(network(extraTrips, extraTimes, true));
    }

    private TransitNetwork network(String extraTrips, String extraTimes, boolean withDirectTrain) throws Exception {
        String directTrip = withDirectTrain ? "G,DIRECT_G..S,Weekday,End,1,\n" : "";
        String directTimes = withDirectTrain ? "DIRECT_G..S,101S,08:05:00,08:05:00,1\nDIRECT_G..S,104S,09:30:00,09:30:00,2\n" : "";
        Map<String, String> files = TestScheduleZip.validFiles();
        files.put("stops.txt", files.get("stops.txt") + "104,231 St,40.8,-73.9,1,\n104S,231 St,40.8,-73.9,,104\n");
        files.put("routes.txt", "route_id,route_short_name,route_long_name,route_color,route_text_color\n1,1,x,0,0\n2,2,x,0,0\nG,G,x,0,0\n");
        files.put("trips.txt", "route_id,trip_id,service_id,trip_headsign,direction_id,shape_id\n" + """
                1,A_1..S,Weekday,End,1,
                1,B_1..S,Weekday,End,1,
                1,C_1..S,Weekday,End,1,
                2,D_2..S,Weekday,End,1,
                2,E_2..S,Weekday,End,1,
                """ + directTrip + extraTrips);
        files.put("stop_times.txt", "trip_id,stop_id,arrival_time,departure_time,stop_sequence\n" + """
                A_1..S,101S,08:00:00,08:00:00,1
                A_1..S,103S,08:10:00,08:10:00,2
                B_1..S,101S,08:20:00,08:20:00,1
                B_1..S,103S,08:30:00,08:30:00,2
                C_1..S,101S,11:40:00,11:40:00,1
                C_1..S,103S,11:50:00,11:50:00,2
                D_2..S,103S,08:40:00,08:40:00,1
                D_2..S,104S,08:45:00,08:45:00,2
                E_2..S,103S,12:00:00,12:00:00,1
                E_2..S,104S,12:05:00,12:05:00,2
                """ + directTimes + extraTimes);
        files.put("transfers.txt", "from_stop_id,to_stop_id,transfer_type,min_transfer_time\n103,103,2,60\n");
        Path zip = TestScheduleZip.write(folder.resolve("trip-" + System.nanoTime() + ".zip"), files);
        Path stations = Files.writeString(folder.resolve("stations.csv"),
                "GTFS Stop ID,Complex ID,North Direction Label,South Direction Label\n");
        return new TransitNetwork(ScheduleParser.parse(zip, stations));
    }
}
