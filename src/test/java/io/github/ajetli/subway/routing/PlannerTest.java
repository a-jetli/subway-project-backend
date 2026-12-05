package io.github.ajetli.subway.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ajetli.subway.alerts.ClosedTrack;
import io.github.ajetli.subway.routing.Journey.LegType;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ScheduleParser;
import io.github.ajetli.subway.schedule.TestScheduleZip;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Three stations on a line, Monday Nov 23 2026: 101, then 103, then 104.
 * The 1 stops at all three (8:00, 8:10, 8:20). The 2 runs only 103 to 104, leaving 103 at 8:12 and
 * arriving 104 at 8:15. Riding the 1 to 103 and changing to the 2 saves 5 minutes, if the change is quick enough.
 */
class PlannerTest {

    // 7:55 AM New York time on Monday Nov 23 2026.
    private static final Instant MONDAY_7_55 = Instant.parse("2026-11-23T12:55:00Z");

    @TempDir
    Path tempFolder;

    @Test
    void raptorOffersTheDirectTrainAndTheFasterTransfer() throws Exception {
        TransitNetwork network = buildNetwork(60);

        List<Journey> journeys = new RaptorPlanner(network).plan(timetable(network), TripEnd.stations(Set.of("101")), TripEnd.stations(Set.of("104")), MONDAY_7_55);

        assertEquals(2, journeys.size());
        assertEquals(1, journeys.get(0).rides());
        assertEquals(Instant.parse("2026-11-23T13:20:00Z"), journeys.get(0).arrival());
        assertEquals(2, journeys.get(1).rides());
        assertEquals(Instant.parse("2026-11-23T13:15:00Z"), journeys.get(1).arrival());
    }

    @Test
    void theFastestOptionTakesTheTransfer() throws Exception {
        TransitNetwork network = buildNetwork(60);

        List<Journey> journeys = new RaptorPlanner(network).plan(timetable(network), TripEnd.stations(Set.of("101")), TripEnd.stations(Set.of("104")), MONDAY_7_55);
        Journey journey = journeys.get(journeys.size() - 1);

        assertEquals(Instant.parse("2026-11-23T13:15:00Z"), journey.arrival());
        assertEquals("1", journey.legs().get(0).routeId());
        assertEquals("2", journey.legs().get(1).routeId());
        assertEquals(LegType.RIDE, journey.legs().get(1).type());
    }

    @Test
    void aChangeTooSlowToCatchTheOtherTrainMeansStayingOn() throws Exception {
        // 3 minutes to change at 103: ready at 8:13, but the 2 left at 8:12.
        TransitNetwork network = buildNetwork(180);

        List<Journey> raptorJourneys = new RaptorPlanner(network).plan(timetable(network), TripEnd.stations(Set.of("101")), TripEnd.stations(Set.of("104")), MONDAY_7_55);

        assertEquals(1, raptorJourneys.size());
        assertEquals(Instant.parse("2026-11-23T13:20:00Z"), raptorJourneys.get(0).arrival());
    }

    @Test
    void startingAtTheDestinationGivesNoJourney() throws Exception {
        // Every journey takes a train, and no train here leaves 103 and comes back to it.
        TransitNetwork network = buildNetwork(60);

        List<Journey> raptorJourneys = new RaptorPlanner(network).plan(timetable(network), TripEnd.stations(Set.of("103")), TripEnd.stations(Set.of("103")), MONDAY_7_55);

        assertTrue(raptorJourneys.isEmpty());
    }

    @Test
    void noTrainLeftInTheWindowMeansNoJourney() throws Exception {
        TransitNetwork network = buildNetwork(60);
        Instant afterTheLastTrain = Instant.parse("2026-11-23T14:00:00Z");
        Timetable timetable = new Timetable(network, afterTheLastTrain, Duration.ofHours(1));

        assertTrue(new RaptorPlanner(network).plan(timetable, TripEnd.stations(Set.of("101")), TripEnd.stations(Set.of("104")), afterTheLastTrain).isEmpty());
    }

    @Test
    void walkingIsNeverTheAnswerEvenWhenItIsFaster() throws Exception {
        // Walking from 101 to 103 takes 1 minute (7:56). The 1 gets there at 8:10, and that's the answer.
        TransitNetwork network = buildNetwork("101,103,2,60\n", "");

        List<Journey> journeys = new RaptorPlanner(network).plan(timetable(network), TripEnd.stations(Set.of("101")), TripEnd.stations(Set.of("103")), MONDAY_7_55);

        assertEquals(1, journeys.size());
        assertEquals(1, journeys.get(0).rides());
        assertEquals(Instant.parse("2026-11-23T13:10:00Z"), journeys.get(0).arrival());
    }

    @Test
    void aLaterTrainThatOvertakesIsTheOneToTake() throws Exception {
        // Same stops as the 2, leaving 103 two minutes later but arriving at 104 a minute sooner.
        TransitNetwork network = buildNetwork("", "2,FAST_2..S08R,Weekday,Flatbush Av,1,\n",
                "FAST_2..S08R,103S,08:14:00,08:14:00,1\nFAST_2..S08R,104S,08:14:30,08:14:30,2\n");
        Instant at8 = Instant.parse("2026-11-23T13:00:00Z");
        Timetable timetable = new Timetable(network, at8, Duration.ofHours(2));

        List<Journey> raptor = new RaptorPlanner(network).plan(timetable, TripEnd.stations(Set.of("103")), TripEnd.stations(Set.of("104")), at8);

        assertEquals(Instant.parse("2026-11-23T13:14:30Z"), raptor.get(0).arrival());
    }

    @Test
    void aTrainLeavingAtTheSameMomentButArrivingSoonerIsTheOneToTake() throws Exception {
        // EARLY_1 leaves 103 at 8:10 like the 1 local, but gets to 104 at 8:14 instead of 8:20.
        // A rider at 101 boards the local at 8:00; a rider at 103 should still pick EARLY_1.
        TransitNetwork network = buildNetwork("", "1,EARLY_1..S03R,Weekday,South Ferry,1,\n",
                "EARLY_1..S03R,101S,07:50:00,07:50:00,1\nEARLY_1..S03R,103S,08:10:00,08:10:00,2\nEARLY_1..S03R,104S,08:14:00,08:14:00,3\n");

        List<Journey> raptor = new RaptorPlanner(network).plan(timetable(network), TripEnd.stations(Set.of("101", "103")), TripEnd.stations(Set.of("104")), MONDAY_7_55);

        assertEquals(Instant.parse("2026-11-23T13:14:00Z"), raptor.get(0).arrival());
    }

    @Test
    void twoWalksInARowBecomeOneWalk() throws Exception {
        // 101 to 103 is a one-minute walk, and 103 to 104 another.
        TransitNetwork network = buildNetwork("101,103,2,60\n103,104,2,60\n", "");

        assertTrue(network.walksFrom("101").contains(new TransitNetwork.Walk("104", 120)));
    }

    @Test
    void aDayLongWindowOverTheSpringClockChangeReachesMonday() throws Exception {
        // Clocks skip from 2 AM to 3 AM on Sunday Mar 14 2027, so 24 hours after 11:30 PM Saturday is 12:30 AM Monday.
        TransitNetwork network = buildNetwork("", "1,NIGHT_1..S03R,Weekday,South Ferry,1,\n",
                "NIGHT_1..S03R,101S,00:10:00,00:10:00,1\nNIGHT_1..S03R,103S,00:15:00,00:15:00,2\nNIGHT_1..S03R,104S,00:20:00,00:20:00,3\n");
        Instant saturday11_30pm = Instant.parse("2027-03-14T04:30:00Z");
        Timetable timetable = new Timetable(network, saturday11_30pm, Duration.ofHours(24));

        List<Journey> journeys = new RaptorPlanner(network).plan(timetable, TripEnd.stations(Set.of("101")), TripEnd.stations(Set.of("104")), saturday11_30pm);

        assertEquals(1, journeys.size());
        assertEquals(Instant.parse("2027-03-15T04:20:00Z"), journeys.get(0).arrival());
    }

    @Test
    void halfASecondAfterTheTrainLeftIsTooLate() throws Exception {
        // The 1 leaves 101 at exactly 8:00:00. Asking at 8:00:00.5 must not board it.
        TransitNetwork network = buildNetwork(60);
        Instant justAfter8 = Instant.parse("2026-11-23T13:00:00.500Z");
        Timetable timetable = new Timetable(network, justAfter8, Duration.ofHours(2));

        assertTrue(new RaptorPlanner(network).plan(timetable, TripEnd.stations(Set.of("101")), TripEnd.stations(Set.of("104")), justAfter8).isEmpty());
    }

    @Test
    void aJourneyNeverArrivesBeforeItLeaves() throws Exception {
        TransitNetwork network = buildNetwork(60);
        Instant askedFor = MONDAY_7_55.plusMillis(500);

        Journey journey = new RaptorPlanner(network).plan(timetable(network), TripEnd.stations(Set.of("101")), TripEnd.stations(Set.of("104")), askedFor).get(0);

        assertTrue(!journey.arrival().isBefore(journey.departure()));
    }

    @Test
    void theServiceDayThatStartsTheNightBeforeTheSpringClockChangeIsRead() throws Exception {
        // On Sunday Mar 14 2027 the service day starts at 11 PM Saturday, so NIGHT_1's 00:15 is 11:15 PM Saturday.
        Map<String, String> files = scheduleFiles("", "1,NIGHT_1..S03R,Weekday,South Ferry,1,\n",
                "NIGHT_1..S03R,101S,00:15:00,00:15:00,1\nNIGHT_1..S03R,103S,00:20:00,00:20:00,2\nNIGHT_1..S03R,104S,00:25:00,00:25:00,3\n");
        files.put("calendar_dates.txt", "service_id,date,exception_type\nWeekday,20270314,1\n");
        TransitNetwork network = networkFrom(files, TestScheduleZip.writeStations(tempFolder));
        Instant saturday6_30pm = Instant.parse("2027-03-13T23:30:00Z");
        Timetable timetable = new Timetable(network, saturday6_30pm, Duration.ofHours(5));

        List<Journey> journeys = new RaptorPlanner(network).plan(timetable, TripEnd.stations(Set.of("101")), TripEnd.stations(Set.of("104")), saturday6_30pm);

        assertEquals(1, journeys.size());
        assertEquals(Instant.parse("2027-03-14T04:25:00Z"), journeys.get(0).arrival());
    }

    @Test
    void twoTransferRowsForOneStationPairGiveOneWalkWithTheShorterTime() throws Exception {
        // One row joins the stations, the other their platforms. Both are a walk from 101 to 103.
        TransitNetwork network = buildNetwork("101,103,2,300\n101S,103S,2,60\n", "");

        assertEquals(List.of(new TransitNetwork.Walk("103", 60)), network.walksFrom("101"));
    }

    @Test
    void aTripWithNoStopsDoesNotBreakEverySearch() throws Exception {
        TransitNetwork network = buildNetwork("", "1,EMPTY_1..S03R,Weekday,South Ferry,1,\n", "");

        assertEquals(1, new RaptorPlanner(network).plan(timetable(network), TripEnd.stations(Set.of("101")), TripEnd.stations(Set.of("103")), MONDAY_7_55).size());
    }

    @Test
    void stationsInOneComplexAreWalkableEvenWithoutATransferRow() throws Exception {
        // South Ferry (1) and Whitehall St (R W) are one complex, but transfers.txt has no row joining them.
        TransitNetwork network = buildNetwork("", "");
        assertEquals(300, network.walksFrom("101").get(0).seconds());
        assertEquals("103", network.walksFrom("101").get(0).toStationId());
    }

    @Test
    void patternStopsAtAndWalksFromCannotBeModifiedByCallers() throws Exception {
        TransitNetwork network = buildNetwork("", "");

        assertThrows(UnsupportedOperationException.class, () -> network.patternStopsAt("101").clear());
        assertThrows(UnsupportedOperationException.class, () -> network.walksFrom("101").clear());
    }

    @Test
    void aRideListsEveryStationItPassesWithItsTime() throws Exception {
        TransitNetwork network = buildNetwork(60);

        Journey direct = new RaptorPlanner(network).plan(timetable(network), TripEnd.stations(Set.of("101")), TripEnd.stations(Set.of("104")), MONDAY_7_55).get(0);

        List<Journey.RideStop> stops = direct.legs().get(0).stops();
        assertEquals(List.of("101", "103", "104"), List.of(stops.get(0).stationId(), stops.get(1).stationId(), stops.get(2).stationId()));
        assertEquals(Instant.parse("2026-11-23T13:00:00Z"), stops.get(0).time());
        assertEquals(Instant.parse("2026-11-23T13:20:00Z"), stops.get(2).time());
    }

    @Test
    void aTripFromAPlaceStartsWithTheWalkToTheStation() throws Exception {
        TransitNetwork network = buildNetwork(60);
        TripEnd twoMinutesFrom101 = TripEnd.place(Map.of("101", 120));

        Journey direct = new RaptorPlanner(network).plan(timetable(network), twoMinutesFrom101, TripEnd.stations(Set.of("104")), MONDAY_7_55).get(0);

        Journey.Leg walk = direct.legs().get(0);
        assertEquals(LegType.WALK, walk.type());
        assertEquals(null, walk.fromStationId());
        assertEquals("101", walk.toStationId());
        assertEquals(MONDAY_7_55, walk.departure());
        assertEquals(Instant.parse("2026-11-23T12:57:00Z"), walk.arrival());
        assertEquals(LegType.RIDE, direct.legs().get(1).type());
    }

    @Test
    void aWalkTooLongToCatchTheTrainMeansNoJourney() throws Exception {
        // 7:55 plus 6 minutes misses the 1 at 8:00, the last train from 101.
        TransitNetwork network = buildNetwork(60);
        TripEnd sixMinutesFrom101 = TripEnd.place(Map.of("101", 360));

        List<Journey> journeys = new RaptorPlanner(network).plan(timetable(network), sixMinutesFrom101, TripEnd.stations(Set.of("104")), MONDAY_7_55);

        assertTrue(journeys.isEmpty());
    }

    @Test
    void aTripToAPlaceEndsWithTheWalkFromTheStation() throws Exception {
        TransitNetwork network = buildNetwork(60);
        TripEnd fiveMinutesFrom104 = TripEnd.place(Map.of("104", 300));

        List<Journey> journeys = new RaptorPlanner(network).plan(timetable(network), TripEnd.stations(Set.of("101")), fiveMinutesFrom104, MONDAY_7_55);

        Journey withChange = journeys.get(1);
        Journey.Leg walk = withChange.legs().get(withChange.legs().size() - 1);
        assertEquals(LegType.WALK, walk.type());
        assertEquals("104", walk.fromStationId());
        assertEquals(null, walk.toStationId());
        // The 2 reaches 104 at 8:15, then 5 minutes on foot.
        assertEquals(Instant.parse("2026-11-23T13:20:00Z"), withChange.arrival());
    }

    @Test
    void aShorterWalkToAFartherStationCanWin() throws Exception {
        // Ending near both 103 and 104: getting off the 1 at 103 (8:10) and walking 2 minutes beats riding on.
        TransitNetwork network = buildNetwork(60);
        TripEnd nearBoth = TripEnd.place(Map.of("103", 120, "104", 60));

        Journey journey = new RaptorPlanner(network).plan(timetable(network), TripEnd.stations(Set.of("101")), nearBoth, MONDAY_7_55).get(0);

        assertEquals("103", journey.legs().get(0).toStationId());
        assertEquals(Instant.parse("2026-11-23T13:12:00Z"), journey.arrival());
    }

    @Test
    void theTripPlannerLeavesThePlaceJustInTimeForTheTrain() throws Exception {
        // The 1 leaves 101 at 8:00 and the walk takes 2 minutes, so the rider leaves at 7:58, not 7:55.
        TransitNetwork network = buildNetwork(60);
        TripEnd twoMinutesFrom101 = TripEnd.place(Map.of("101", 120));

        TripPlan plan = new TripPlanner(network).plan(twoMinutesFrom101, TripEnd.stations(Set.of("104")), MONDAY_7_55,
                ClosedTrack.NONE);

        assertEquals(Instant.parse("2026-11-23T12:58:00Z"), plan.journeys().get(0).departure());
    }

    @Test
    void aTripFromAPlaceWithATightChangeStillLeavesJustInTime() throws Exception {
        // The 2-ride trip changes at 103 with 2 minutes to spare, under the 3 the planner wants, so it can't be moved
        // later as a whole. The walk to the 8:00 train can still start at 7:58 instead of 7:55.
        TransitNetwork network = buildNetwork(60);
        TripEnd twoMinutesFrom101 = TripEnd.place(Map.of("101", 120));

        TripPlan plan = new TripPlanner(network).plan(twoMinutesFrom101, TripEnd.stations(Set.of("104")), MONDAY_7_55,
                ClosedTrack.NONE);

        Journey withChange = plan.journeys().get(1);
        assertEquals(2, withChange.rides());
        assertEquals(Instant.parse("2026-11-23T12:58:00Z"), withChange.departure());
        assertEquals(Instant.parse("2026-11-23T13:00:00Z"), withChange.legs().get(0).arrival());
    }

    @Test
    void aTripFromAPlaceDoesNotWalkOnThroughATransferPassage() throws Exception {
        // The place is 2 minutes from 101 only. 101 to 103 is a 1-minute passage, which would reach 103 at 7:58.
        TransitNetwork network = buildNetwork("101,103,2,60\n", "");
        TripEnd twoMinutesFrom101 = TripEnd.place(Map.of("101", 120));

        List<Journey> journeys = new RaptorPlanner(network).plan(timetable(network), twoMinutesFrom101, TripEnd.stations(Set.of("104")), MONDAY_7_55);

        for (Journey journey : journeys) {
            assertNoTwoWalksInARow(journey);
        }
    }

    @Test
    void aTripToAPlaceWalksOutFromTheStationTheTrainStopsAt() throws Exception {
        // The place is 1 minute from 104 only. Getting off at 103 (8:10) and taking the 1-minute passage to 104
        // would be two walks in a row. The 2 reaches 104 at 8:15, so 8:16 on foot is the fastest allowed.
        TransitNetwork network = buildNetwork("103,104,2,60\n", "");
        TripEnd oneMinuteFrom104 = TripEnd.place(Map.of("104", 60));

        List<Journey> journeys = new RaptorPlanner(network).plan(timetable(network), TripEnd.stations(Set.of("101")), oneMinuteFrom104, MONDAY_7_55);

        Journey fastest = journeys.get(journeys.size() - 1);
        assertEquals(Instant.parse("2026-11-23T13:16:00Z"), fastest.arrival());
        for (Journey journey : journeys) {
            assertNoTwoWalksInARow(journey);
        }
    }

    private static void assertNoTwoWalksInARow(Journey journey) {
        for (int index = 1; index < journey.legs().size(); index++) {
            boolean bothWalks = journey.legs().get(index - 1).type() == LegType.WALK && journey.legs().get(index).type() == LegType.WALK;
            assertTrue(!bothWalks, "two walks in a row: " + journey.legs());
        }
    }

    @Test
    void aPlaceWalksToEveryStationWithin800Meters() throws Exception {
        TransitNetwork network = buildNetwork(60);

        // At 101. 238 St (103) is about 545 m away; 231 St (104) is about 1.25 km.
        TripEnd at101 = Walking.tripEndAt(network, 40.889248, -73.898583);

        assertEquals(Set.of("101", "103"), at101.stationIds());
        assertEquals(0, at101.walkSeconds("101"));
    }

    @Test
    void aPlaceWithNoStationWithin800MetersWalksToTheThreeClosest() throws Exception {
        TransitNetwork network = buildNetwork(60);

        // Times Square, about 23 km south.
        TripEnd farAway = Walking.tripEndAt(network, 40.7559, -73.9871);

        assertEquals(Set.of("101", "103", "104"), farAway.stationIds());
    }

    @Test
    void aWalkIsTheStraightLinePlus20PercentAt4Point8KilometersAnHour() {
        // 1,000 m becomes 1,200 m, which takes 900 seconds at 4.8 km/h.
        assertEquals(900, Walking.secondsToWalk(1000));
    }

    private Timetable timetable(TransitNetwork network) {
        return new Timetable(network, MONDAY_7_55, Duration.ofHours(2));
    }

    private TransitNetwork buildNetwork(int changeSecondsAt103) throws Exception {
        return build("103,103,2," + changeSecondsAt103 + "\n", "", "", TestScheduleZip.writeStations(tempFolder));
    }

    private TransitNetwork buildNetwork(String transferRows, String extraTrips) throws Exception {
        return buildNetwork(transferRows, extraTrips, "");
    }

    /** With no transfer rows, 101 and 103 are put in one complex to test the fallback walk. */
    private TransitNetwork buildNetwork(String transferRows, String extraTrips, String extraStopTimes) throws Exception {
        String complexOf103 = "294";
        if (transferRows.isEmpty() && extraTrips.isEmpty()) {
            complexOf103 = "293";
        }
        Path stations = Files.writeString(tempFolder.resolve("complexes.csv"),
                "GTFS Stop ID,Complex ID,North Direction Label,South Direction Label\n"
                + "101,293,Last Stop,Manhattan\n103," + complexOf103 + ",Van Cortlandt,Manhattan\n");
        return build(transferRows, extraTrips, extraStopTimes, stations);
    }

    private TransitNetwork build(String transferRows, String extraTrips, String extraStopTimes, Path stations) throws Exception {
        return networkFrom(scheduleFiles(transferRows, extraTrips, extraStopTimes), stations);
    }

    private TransitNetwork networkFrom(Map<String, String> files, Path stations) throws Exception {
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), files);
        Schedule schedule = ScheduleParser.parse(zip, stations);
        return new TransitNetwork(schedule);
    }

    private Map<String, String> scheduleFiles(String transferRows, String extraTrips, String extraStopTimes) {
        Map<String, String> files = TestScheduleZip.validFiles();
        files.put("stops.txt", """
                stop_id,stop_name,stop_lat,stop_lon,location_type,parent_station
                101,Van Cortlandt Park-242 St,40.889248,-73.898583,1,
                101S,Van Cortlandt Park-242 St,40.889248,-73.898583,,101
                103,238 St,40.884667,-73.90087,1,
                103S,238 St,40.884667,-73.90087,,103
                104,231 St,40.878856,-73.904834,1,
                104S,231 St,40.878856,-73.904834,,104
                """);
        files.put("routes.txt", """
                agency_id,route_id,route_short_name,route_long_name,route_type,route_desc,route_url,route_color,route_text_color,route_sort_order
                MTA NYCT,1,1,Broadway - 7 Avenue Local,1,,,D82233,FFFFFF,1
                MTA NYCT,2,2,7 Avenue Express,1,,,D82233,FFFFFF,2
                """);
        files.put("trips.txt", """
                route_id,trip_id,service_id,trip_headsign,direction_id,shape_id
                1,LOCAL_1..S03R,Weekday,South Ferry,1,
                2,EXPRESS_2..S08R,Weekday,Flatbush Av,1,
                """ + extraTrips);
        files.put("stop_times.txt", """
                trip_id,stop_id,arrival_time,departure_time,stop_sequence
                LOCAL_1..S03R,101S,08:00:00,08:00:00,1
                LOCAL_1..S03R,103S,08:10:00,08:10:00,2
                LOCAL_1..S03R,104S,08:20:00,08:20:00,3
                EXPRESS_2..S08R,103S,08:12:00,08:12:00,1
                EXPRESS_2..S08R,104S,08:15:00,08:15:00,2
                """ + extraStopTimes);
        files.put("transfers.txt", "from_stop_id,to_stop_id,transfer_type,min_transfer_time\n" + transferRows);
        return files;
    }
}
