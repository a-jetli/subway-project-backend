package io.github.ajetli.subway.realtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.TestScheduleZip;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TripMatcherTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 23);
    private static final LocalDate SATURDAY = LocalDate.of(2026, 11, 28);

    @TempDir
    Path tempFolder;

    private TripMatcher matcher;
    private Map<String, String> scheduleFiles;

    @BeforeEach
    void buildMatcher() throws Exception {
        Map<String, String> files = TestScheduleZip.validFiles();
        files.put("routes.txt", """
                agency_id,route_id,route_short_name,route_long_name,route_type,route_desc,route_url,route_color,route_text_color,route_sort_order
                MTA NYCT,1,1,Broadway - 7 Avenue Local,1,,,D82233,FFFFFF,1
                MTA NYCT,A,A,8 Avenue Express,1,,,0062CF,FFFFFF,2
                MTA NYCT,G,G,Brooklyn-Queens Crosstown,1,,,6CBE45,FFFFFF,3
                """);
        // "Extra" runs only on Monday Nov 23 (calendar_dates.txt), alongside "Weekday".
        files.put("trips.txt", """
                route_id,trip_id,service_id,trip_headsign,direction_id,shape_id
                G,AFA-Weekday-00_066400_G..N14R,Weekday,Court Sq,0,
                A,AFA-Weekday-00_069800_A..S58R,Weekday,Far Rockaway,1,
                A,D-Weekday-00_030550_A..S05R,Weekday,Coney Island,1,
                A,LONG-Weekday-00_039450_A..S35R,Weekday,Hudson Yards,1,
                A,SHORT-Weekday-00_039450_A..S38R,Weekday,Hudson Yards,1,
                A,TWO-Weekday-00_070000_A..S58R,Weekday,Far Rockaway,1,
                A,TWO-Weekday-00_070000_A..S05R,Weekday,Lefferts Blvd,1,
                1,AFA-Weekday-00_138450_1..S15R,Weekday,South Ferry,1,
                1,DUP-Weekday-00_100000_1..S15R,Weekday,South Ferry,1,
                1,DUP-Extra-00_100000_1..S15R,Extra,South Ferry,1,
                1,DIFF-Weekday-00_110000_1..S15R,Weekday,South Ferry,1,
                1,DIFF-Extra-00_110000_1..S15R,Extra,South Ferry,1,
                1,SIR-Weekday-08_034600_SI..N03R,Weekday,St George,0,
                1,DAY-Weekday-00_006000_1..N15R,Weekday,Van Cortlandt,0,
                1,NIGHT-Weekday-00_150000_1..N15R,Weekday,Van Cortlandt,0,
                """);
        files.put("stop_times.txt", """
                trip_id,stop_id,arrival_time,departure_time,stop_sequence
                TWO-Weekday-00_070000_A..S58R,101S,11:40:00,11:40:00,1
                TWO-Weekday-00_070000_A..S05R,103S,11:40:00,11:40:00,1
                DUP-Weekday-00_100000_1..S15R,101S,16:40:00,16:40:00,1
                DUP-Extra-00_100000_1..S15R,101S,16:40:00,16:40:00,1
                DIFF-Weekday-00_110000_1..S15R,101S,18:20:00,18:20:00,1
                DIFF-Extra-00_110000_1..S15R,101S,18:25:00,18:25:00,1
                DAY-Weekday-00_006000_1..N15R,101S,01:00:00,01:00:00,1
                AFA-Weekday-00_138450_1..S15R,101S,23:04:30,23:04:30,1
                D-Weekday-00_030550_A..S05R,101S,05:05:30,05:05:30,1
                D-Weekday-00_030550_A..S05R,103S,05:07:30,05:09:30,2
                D-Weekday-00_030550_A..S05R,104S,05:11:30,05:11:30,3
                LONG-Weekday-00_039450_A..S35R,101S,06:34:30,06:34:30,1
                LONG-Weekday-00_039450_A..S35R,103S,06:39:00,06:39:00,2
                LONG-Weekday-00_039450_A..S35R,104S,06:45:00,06:45:00,3
                SHORT-Weekday-00_039450_A..S38R,103S,06:34:30,06:34:30,1
                SHORT-Weekday-00_039450_A..S38R,104S,06:40:30,06:40:30,2
                NIGHT-Weekday-00_150000_1..N15R,101S,25:00:00,25:00:00,1
                """);
        files.put("stops.txt", files.get("stops.txt") + """
                104,231 St,40.878856,-73.904834,1,
                104S,231 St,40.878856,-73.904834,,104
                """);
        files.put("calendar_dates.txt", """
                service_id,date,exception_type
                Extra,20261123,1
                """);
        scheduleFiles = files;
        rebuildMatcher();
    }

    private void rebuildMatcher() throws Exception {
        Schedule schedule = TestScheduleZip.parse(tempFolder, scheduleFiles);
        matcher = new TripMatcher(schedule);
    }

    @Test
    void equalLiveTripsRemainSeparateWhenPairingInOrder() {
        LiveTrip first = live("039450_A..S", stop("103S", "11:38:30"), stop("104S", "11:44:30"));
        LiveTrip second = live("039450_A..S", stop("103S", "11:38:30"), stop("104S", "11:44:30"));
        assertEquals(first, second);

        List<MatchedTrain> matched = matcher.matchAll(List.of(first, second));

        assertEquals("SHORT-Weekday-00_039450_A..S38R", matched.get(0).match().orElseThrow().scheduledTrip().tripId());
        assertEquals("LONG-Weekday-00_039450_A..S35R", matched.get(1).match().orElseThrow().scheduledTrip().tripId());
    }

    @Test
    void matchesALiveIdToTheEndOfAScheduleTripId() {
        TripMatch match = matcher.match(liveTrip("066400_G..N14R", "G", MONDAY)).orElseThrow();

        assertEquals("AFA-Weekday-00_066400_G..N14R", match.scheduledTrip().tripId());
        assertEquals(MatchMethod.EXACT_ID, match.method());
    }

    @Test
    void ignoresTripsThatDoNotRunOnTheTrainsStartDate() {
        Optional<TripMatch> match = matcher.match(liveTrip("066400_G..N14R", "G", SATURDAY));

        assertTrue(match.isEmpty());
    }

    @Test
    void matchesALiveIdWithoutAPathCodeByStartTimeRouteAndDirection() {
        TripMatch match = matcher.match(liveTrip("069800_A..S", "A", MONDAY)).orElseThrow();

        assertEquals("AFA-Weekday-00_069800_A..S58R", match.scheduledTrip().tripId());
        assertEquals(MatchMethod.START_TIME_ROUTE_DIRECTION, match.method());
    }

    @Test
    void doesNotGuessWhenTwoDifferentTripsShareAStartTimeRouteAndDirection() {
        Optional<TripMatch> match = matcher.match(liveTrip("070000_A..S", "A", MONDAY));

        assertTrue(match.isEmpty());
    }

    @Test
    void doesNotMatchALivePathCodeTheScheduleDoesNotHave() {
        Optional<TripMatch> match = matcher.match(liveTrip("069800_A..S99R", "A", MONDAY));

        assertTrue(match.isEmpty());
    }

    @Test
    void matchesALiveIdThatIs24HoursAhead() {
        Instant nearScheduledTime = Instant.parse("2026-11-24T04:05:00Z");
        LiveTrip live = new LiveTrip("282450_1..S15R", "1", MONDAY, true,
                List.of(new LiveStopTime("101S", nearScheduledTime, null)));

        TripMatch match = matcher.match(live).orElseThrow();

        assertEquals("AFA-Weekday-00_138450_1..S15R", match.scheduledTrip().tripId());
        assertEquals(MatchMethod.EXACT_ID, match.method());
        LiveTrip aDayTooLate = new LiveTrip(live.tripId(), live.routeId(), MONDAY, true,
                List.of(new LiveStopTime("101S", nearScheduledTime.plusSeconds(24 * 60 * 60), null)));
        assertTrue(matcher.match(aDayTooLate).isEmpty());
    }

    @Test
    void treatsTwoIdenticalTripsRunningTheSameDayAsOne() {
        TripMatch match = matcher.match(liveTrip("100000_1..S15R", "1", MONDAY)).orElseThrow();

        assertEquals("DUP-Extra-00_100000_1..S15R", match.scheduledTrip().tripId());
    }

    @Test
    void doesNotGuessBetweenTwoDifferentTripsWithTheSameId() {
        Optional<TripMatch> match = matcher.match(liveTrip("110000_1..S15R", "1", MONDAY));

        assertTrue(match.isEmpty());
    }

    @Test
    void matchesStatenIslandIdsThatUseOneDotLiveAndTwoInTheSchedule() {
        TripMatch match = matcher.match(liveTrip("034600_SI.N03R", "SI", MONDAY)).orElseThrow();

        assertEquals("SIR-Weekday-08_034600_SI..N03R", match.scheduledTrip().tripId());
    }

    @Test
    void neverMatchesATrainToATripADayAway() {
        // "150000" is both 25:00 as written and, 24 hours earlier, 1:00. The live time says which one it is.
        Instant oneAmMonday = Instant.parse("2026-11-23T06:02:00Z");
        LiveTrip live = new LiveTrip("150000_1..N15R", "1", MONDAY, true, List.of(new LiveStopTime("101S", oneAmMonday, null)));

        assertEquals("DAY-Weekday-00_006000_1..N15R", matcher.match(live).orElseThrow().scheduledTrip().tripId());
    }

    @Test
    void matchesAnIdNamedAfterWhenTheTrainLeavesItsSecondStop() {
        // The schedule calls this train 030550 (5:05:30, its first stop). The live feed calls it 030950 (5:09:30, its second).
        LiveTrip live = live("030950_A..S", stop("104S", "10:12:00"));

        assertEquals("D-Weekday-00_030550_A..S05R", matcher.match(live).orElseThrow().scheduledTrip().tripId());
    }

    @Test
    void secondStopMatchingAlsoTriesAnId24HoursEarlier() {
        LiveTrip live = live("174950_A..S", stop("104S", "10:12:00"));

        TripMatch match = matcher.match(live).orElseThrow();

        assertEquals("D-Weekday-00_030550_A..S05R", match.scheduledTrip().tripId());
        assertEquals(MatchMethod.SECOND_STOP_TIME_ROUTE_DIRECTION, match.method());
    }

    @Test
    void jAndZTrainsWithTheSameLiveIdCannotReserveEachOthersTrips() throws Exception {
        checkSeparateRoutes("J", "Z");
    }

    @Test
    void nAndWTrainsWithTheSameLiveIdCannotReserveEachOthersTrips() throws Exception {
        checkSeparateRoutes("N", "W");
    }

    private void checkSeparateRoutes(String lineCode, String otherRoute) throws Exception {
        scheduleFiles.put("routes.txt", scheduleFiles.get("routes.txt")
                + "MTA NYCT," + lineCode + "," + lineCode + ",Local,1,,,FFFFFF,000000,4\n"
                + "MTA NYCT," + otherRoute + "," + otherRoute + ",Express,1,,,FFFFFF,000000,5\n");
        String longId = "LONG-Weekday-00_039450_" + lineCode + "..S35R";
        String shortId = "SHORT-Weekday-00_039450_" + lineCode + "..S38R";
        String otherId = "OTHER-Weekday-00_039450_" + lineCode + "..S99R";
        scheduleFiles.put("trips.txt", scheduleFiles.get("trips.txt")
                + lineCode + "," + longId + ",Weekday,Terminal,1,\n"
                + lineCode + "," + shortId + ",Weekday,Terminal,1,\n"
                + otherRoute + "," + otherId + ",Weekday,Terminal,1,\n");
        scheduleFiles.put("stop_times.txt", scheduleFiles.get("stop_times.txt")
                + longId + ",101S,06:34:30,06:34:30,1\n"
                + longId + ",103S,06:39:00,06:39:00,2\n"
                + shortId + ",103S,06:34:30,06:34:30,1\n"
                + otherId + ",101S,06:34:30,06:34:30,1\n");
        rebuildMatcher();
        String liveId = "039450_" + lineCode + "..S";
        LiveTrip ambiguous = new LiveTrip(liveId, lineCode, MONDAY, true, List.of(stop("103S", "11:40:00")));
        LiveTrip other = new LiveTrip(liveId, otherRoute, MONDAY, true, List.of(stop("101S", "11:35:00")));

        List<MatchedTrain> matches = matcher.matchAll(List.of(ambiguous, other));

        assertTrue(matches.get(0).match().isEmpty());
        assertEquals(otherRoute, matches.get(1).match().orElseThrow().scheduledTrip().routeId());
    }

    @Test
    void identicalScheduledCopiesCountOnceWhenReservingAndPairingTrips() throws Exception {
        scheduleFiles.put("trips.txt", scheduleFiles.get("trips.txt")
                + "A,LONG-Extra-00_039450_A..S35R,Extra,Hudson Yards,1,\n");
        scheduleFiles.put("stop_times.txt", scheduleFiles.get("stop_times.txt") + """
                LONG-Extra-00_039450_A..S35R,101S,06:34:30,06:34:30,1
                LONG-Extra-00_039450_A..S35R,103S,06:39:00,06:39:00,2
                LONG-Extra-00_039450_A..S35R,104S,06:45:00,06:45:00,3
                """);
        rebuildMatcher();
        LiveTrip fromTerminal = live("039450_A..S", stop("101S", "11:34:30"), stop("103S", "11:39:00"));
        LiveTrip shortRun = live("039450_A..S", stop("103S", "11:40:00"), stop("104S", "11:46:00"));

        List<MatchedTrain> reserved = matcher.matchAll(List.of(fromTerminal, shortRun));

        assertEquals("LONG-Extra-00_039450_A..S35R", reserved.get(0).match().orElseThrow().scheduledTrip().tripId());
        assertEquals("SHORT-Weekday-00_039450_A..S38R", reserved.get(1).match().orElseThrow().scheduledTrip().tripId());
        LiveTrip behind = live("039450_A..S", stop("103S", "11:43:00"), stop("104S", "11:49:00"));
        List<MatchedTrain> paired = matcher.matchAll(List.of(behind, shortRun));
        assertEquals("LONG-Extra-00_039450_A..S35R", paired.get(0).match().orElseThrow().scheduledTrip().tripId());
        assertEquals("SHORT-Weekday-00_039450_A..S38R", paired.get(1).match().orElseThrow().scheduledTrip().tripId());
    }

    @Test
    void aSecondStopMatchMustFitTheTrainsStopsAndTimes() {
        LiveTrip hoursLate = live("030950_A..S", stop("104S", "12:12:00"));
        LiveTrip otherStops = live("030950_A..S", stop("101S", "10:06:00"), stop("999S", "10:20:00"));

        assertTrue(matcher.match(hoursLate).isEmpty());
        assertTrue(matcher.match(otherStops).isEmpty());
    }

    @Test
    void twoTrainsWithOneIdAreToldApartByTheirStops() {
        LiveTrip fromTheTerminal = live("039450_A..S", stop("101S", "11:34:30"), stop("103S", "11:39:00"));

        assertEquals("LONG-Weekday-00_039450_A..S35R", matcher.match(fromTheTerminal).orElseThrow().scheduledTrip().tripId());
    }

    @Test
    void twoTrainsWithOneIdArePairedInOrderEvenWhenTheFirstRunsLate() {
        // The short-run train is 4 minutes late, so its time alone looks like the long-run train's.
        LiveTrip ahead = live("039450_A..S", stop("103S", "11:38:30"), stop("104S", "11:44:30"));
        LiveTrip behind = live("039450_A..S", stop("103S", "11:43:00"), stop("104S", "11:49:00"));

        List<MatchedTrain> matched = matcher.matchAll(List.of(behind, ahead));

        assertEquals("LONG-Weekday-00_039450_A..S35R", matched.get(0).match().orElseThrow().scheduledTrip().tripId());
        assertEquals("SHORT-Weekday-00_039450_A..S38R", matched.get(1).match().orElseThrow().scheduledTrip().tripId());
    }

    @Test
    void aStopNarrowedMatchReservesItsTripEvenWhenTheOtherTrainRunsLater() {
        LiveTrip fromTheTerminal = live("039450_A..S", stop("101S", "11:34:30"), stop("103S", "11:39:00"));
        LiveTrip delayedShortRun = live("039450_A..S", stop("103S", "11:40:00"), stop("104S", "11:46:00"));

        List<MatchedTrain> matched = matcher.matchAll(List.of(fromTheTerminal, delayedShortRun));
        List<MatchedTrain> reversed = matcher.matchAll(List.of(delayedShortRun, fromTheTerminal));

        assertEquals("LONG-Weekday-00_039450_A..S35R", matched.get(0).match().orElseThrow().scheduledTrip().tripId());
        assertEquals("SHORT-Weekday-00_039450_A..S38R", matched.get(1).match().orElseThrow().scheduledTrip().tripId());
        assertEquals(matched.get(1), reversed.get(0));
        assertEquals(matched.get(0), reversed.get(1));
    }

    @Test
    void orderPairingCannotChooseATripThatSkipsALiveStop() {
        LiveTrip unknownPath = live("039450_A..S", stop("103S", "11:38:30"), stop("999S", "11:44:30"));
        LiveTrip following = live("039450_A..S", stop("103S", "11:43:00"), stop("104S", "11:49:00"));

        List<MatchedTrain> matched = matcher.matchAll(List.of(unknownPath, following));

        assertTrue(matched.get(0).match().isEmpty());
    }

    @Test
    void twoLiveTrainsCannotBothClaimTheSameScheduledTrip() {
        LiveTrip first = live("039450_A..S35R", stop("103S", "11:39:00"));
        LiveTrip second = live("039450_A..S35R", stop("103S", "11:41:00"));

        List<MatchedTrain> matched = matcher.matchAll(List.of(first, second));

        assertTrue(matched.get(0).match().isEmpty());
        assertTrue(matched.get(1).match().isEmpty());
    }

    @Test
    void oneTrainThatCouldBeEitherIsNotGuessed() {
        LiveTrip onlyOneLeft = live("039450_A..S", stop("103S", "11:38:30"), stop("104S", "11:44:30"));

        assertTrue(matcher.match(onlyOneLeft).isEmpty());
    }

    private static LiveTrip live(String tripId, LiveStopTime... stops) {
        return new LiveTrip(tripId, "A", MONDAY, true, List.of(stops));
    }

    private static LiveStopTime stop(String stopId, String utcTime) {
        return new LiveStopTime(stopId, Instant.parse("2026-11-23T" + utcTime + "Z"), null);
    }

    private static LiveTrip liveTrip(String tripId, String routeId, LocalDate startDate) {
        return new LiveTrip(tripId, routeId, startDate, true, List.of());
    }
}
