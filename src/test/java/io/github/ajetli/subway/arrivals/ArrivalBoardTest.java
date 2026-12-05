package io.github.ajetli.subway.arrivals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.github.ajetli.subway.realtime.LiveStopTime;
import io.github.ajetli.subway.realtime.LiveTrip;
import io.github.ajetli.subway.realtime.TripMatcher;
import io.github.ajetli.subway.schedule.Direction;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ScheduleParser;
import io.github.ajetli.subway.schedule.TestScheduleZip;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArrivalBoardTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 23);
    // 11:00 AM in New York on Monday Nov 23 2026.
    private static final Instant MONDAY_11_AM = Instant.parse("2026-11-23T16:00:00Z");
    private static final Duration ONE_HOUR = Duration.ofHours(1);
    // MTA's complex IDs for stations 101 and 103, from TestScheduleZip.STATIONS_CSV.
    private static final String VAN_CORTLANDT_COMPLEX = "293";
    private static final String TWO_THIRTY_EIGHT_ST_COMPLEX = "294";

    @TempDir
    Path tempFolder;

    private ArrivalBoard board;

    @BeforeEach
    void buildBoard() throws Exception {
        Map<String, String> files = TestScheduleZip.validFiles();
        // Station 101 is Van Cortlandt Park-242 St, 103 is 238 St. "Extra" also runs on Monday.
        files.put("trips.txt", """
                route_id,trip_id,service_id,trip_headsign,direction_id,shape_id
                1,A-Weekday-00_066400_1..S03R,Weekday,South Ferry,1,
                1,A-Weekday-00_067400_1..S03R,Weekday,South Ferry,1,
                1,A-Weekday-00_090000_1..S03R,Weekday,South Ferry,1,
                1,DUP-Weekday-00_070400_1..S03R,Weekday,South Ferry,1,
                1,DUP-Extra-00_070400_1..S03R,Extra,South Ferry,1,
                1,LATE-Weekday-00_143900_1..S03R,Weekday,South Ferry,1,
                """);
        files.put("stop_times.txt", """
                trip_id,stop_id,arrival_time,departure_time,stop_sequence
                A-Weekday-00_066400_1..S03R,101S,11:04:00,11:04:00,1
                A-Weekday-00_066400_1..S03R,103S,11:06:00,11:06:00,2
                A-Weekday-00_067400_1..S03R,101S,11:14:00,11:14:00,1
                A-Weekday-00_067400_1..S03R,103S,11:16:00,11:16:00,2
                A-Weekday-00_090000_1..S03R,101S,15:00:00,15:00:00,1
                A-Weekday-00_090000_1..S03R,103S,15:02:00,15:02:00,2
                DUP-Weekday-00_070400_1..S03R,101S,11:44:00,11:44:00,1
                DUP-Weekday-00_070400_1..S03R,103S,11:46:00,11:46:00,2
                DUP-Extra-00_070400_1..S03R,101S,11:44:00,11:44:00,1
                DUP-Extra-00_070400_1..S03R,103S,11:46:00,11:46:00,2
                LATE-Weekday-00_143900_1..S03R,101S,23:59:00,23:59:00,1
                LATE-Weekday-00_143900_1..S03R,103S,24:01:30,24:01:30,2
                LATE-Weekday-00_143900_1..S03R,104S,24:03:00,24:03:00,3
                """);
        files.put("stops.txt", files.get("stops.txt") + """
                104,231 St,40.878856,-73.904834,1,
                104S,231 St,40.878856,-73.904834,,104
                """);
        files.put("calendar_dates.txt", """
                service_id,date,exception_type
                Extra,20261123,1
                """);
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), files);
        Schedule schedule = ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder));
        board = new ArrivalBoard(schedule, new TripMatcher(schedule));
    }

    @Test
    void listsScheduledTrainsInTheNextHourSoonestFirst() {
        List<Arrival> arrivals = board.arrivalsAt(VAN_CORTLANDT_COMPLEX, List.of(), MONDAY_11_AM, ONE_HOUR);

        assertEquals(3, arrivals.size());
        assertEquals(Instant.parse("2026-11-23T16:04:00Z"), arrivals.get(0).time());
        assertEquals(Instant.parse("2026-11-23T16:14:00Z"), arrivals.get(1).time());
        assertEquals(Instant.parse("2026-11-23T16:44:00Z"), arrivals.get(2).time());
        assertEquals(TimeSource.SCHEDULED, arrivals.get(0).source());
        assertEquals("South Ferry", arrivals.get(0).headsign());
        assertEquals("103", arrivals.get(0).lastStationId());
        assertEquals("Manhattan", arrivals.get(0).directionLabel());
        assertNull(arrivals.get(0).delaySeconds());
    }

    @Test
    void aLiveTrainReplacesItsScheduledTripAndShowsItsDelay() {
        LiveTrip twoMinutesLate = liveTrip("066400_1..S03R",
                new LiveStopTime("101S", Instant.parse("2026-11-23T16:06:00Z"), null),
                new LiveStopTime("103S", Instant.parse("2026-11-23T16:08:00Z"), null));

        List<Arrival> arrivals = board.arrivalsAt(VAN_CORTLANDT_COMPLEX, List.of(twoMinutesLate), MONDAY_11_AM, ONE_HOUR);

        assertEquals(3, arrivals.size());
        Arrival first = arrivals.get(0);
        assertEquals(TimeSource.LIVE, first.source());
        assertEquals(Instant.parse("2026-11-23T16:06:00Z"), first.time());
        assertEquals(120L, first.delaySeconds());
        assertEquals("South Ferry", first.headsign());
        assertEquals("103", first.lastStationId());
    }

    @Test
    void aLiveTrainWithNoScheduleMatchShowsWithItsLastStopAsHeadsign() {
        LiveTrip unscheduled = liveTrip("069000_1..S",
                new LiveStopTime("101S", Instant.parse("2026-11-23T16:30:00Z"), null),
                new LiveStopTime("103S", Instant.parse("2026-11-23T16:32:00Z"), null));

        List<Arrival> arrivals = board.arrivalsAt(VAN_CORTLANDT_COMPLEX, List.of(unscheduled), MONDAY_11_AM, ONE_HOUR);

        Arrival liveOnly = arrivals.get(2);
        assertEquals(TimeSource.LIVE, liveOnly.source());
        assertEquals("238 St", liveOnly.headsign());
        assertEquals("103", liveOnly.lastStationId());
        assertEquals(Direction.SOUTH, liveOnly.direction());
        assertNull(liveOnly.delaySeconds());
    }

    @Test
    void marksATripWithNoRealTrainYetAsUnassigned() {
        LiveTrip noTrainYet = new LiveTrip("066400_1..S03R", "1", MONDAY, false,
                List.of(new LiveStopTime("101S", Instant.parse("2026-11-23T16:04:00Z"), null),
                        new LiveStopTime("103S", Instant.parse("2026-11-23T16:06:00Z"), null)));

        List<Arrival> arrivals = board.arrivalsAt(VAN_CORTLANDT_COMPLEX, List.of(noTrainYet), MONDAY_11_AM, ONE_HOUR);

        assertEquals(TimeSource.UNASSIGNED, arrivals.get(0).source());
        assertEquals("103", arrivals.get(0).lastStationId());
        assertEquals(3, arrivals.size());
    }

    @Test
    void leavesOutTrainsThatEndHereBecauseNobodyCanBoardThem() {
        LiveTrip endsAt238 = liveTrip("069000_1..S",
                new LiveStopTime("101S", Instant.parse("2026-11-23T16:30:00Z"), null),
                new LiveStopTime("103S", Instant.parse("2026-11-23T16:32:00Z"), null));

        List<Arrival> arrivals = board.arrivalsAt(TWO_THIRTY_EIGHT_ST_COMPLEX, List.of(endsAt238), MONDAY_11_AM, ONE_HOUR);

        assertEquals(List.of(), arrivals);
    }

    @Test
    void anUnknownComplexHasNoArrivals() {
        List<Arrival> arrivals = board.arrivalsAt("no such complex", List.of(), MONDAY_11_AM, ONE_HOUR);

        assertEquals(0, arrivals.size());
    }

    @Test
    void leavesOutTrainsThatAlreadyLeft() {
        LiveTrip alreadyGone = liveTrip("066400_1..S03R",
                new LiveStopTime("101S", Instant.parse("2026-11-23T15:58:00Z"), null));

        List<Arrival> arrivals = board.arrivalsAt(VAN_CORTLANDT_COMPLEX, List.of(alreadyGone), MONDAY_11_AM, ONE_HOUR);

        assertEquals(2, arrivals.size());
        assertEquals(Instant.parse("2026-11-23T16:14:00Z"), arrivals.get(0).time());
    }

    @Test
    void keepsATrainStandingAtThePlatformUntilItDeparts() {
        LiveTrip atPlatform = liveTrip("066400_1..S03R",
                new LiveStopTime("101S", Instant.parse("2026-11-23T16:04:00Z"), Instant.parse("2026-11-23T16:04:45Z")),
                new LiveStopTime("103S", Instant.parse("2026-11-23T16:06:00Z"), Instant.parse("2026-11-23T16:06:30Z")));

        Instant whileBoarding = Instant.parse("2026-11-23T16:04:20Z");
        List<Arrival> duringStop = board.arrivalsAt(VAN_CORTLANDT_COMPLEX, List.of(atPlatform), whileBoarding, ONE_HOUR);
        assertEquals(3, duringStop.size());
        assertEquals(TimeSource.LIVE, duringStop.get(0).source());
        assertEquals(Instant.parse("2026-11-23T16:04:00Z"), duringStop.get(0).time());
        assertEquals(Instant.parse("2026-11-23T16:04:45Z"), duringStop.get(0).departureTime());

        Instant afterDeparture = Instant.parse("2026-11-23T16:04:46Z");
        List<Arrival> afterLeaving = board.arrivalsAt(VAN_CORTLANDT_COMPLEX, List.of(atPlatform), afterDeparture, ONE_HOUR);
        assertEquals(2, afterLeaving.size());
        assertEquals(Instant.parse("2026-11-23T16:14:00Z"), afterLeaving.get(0).time());
    }

    @Test
    void keepsAScheduledTrainStandingAtThePlatformUntilItDeparts() throws Exception {
        Map<String, String> files = TestScheduleZip.validFiles();
        files.put("trips.txt", """
                route_id,trip_id,service_id,trip_headsign,direction_id,shape_id
                1,DWELL-Weekday-00_048000_1..S03R,Weekday,South Ferry,1,
                """);
        files.put("stop_times.txt", """
                trip_id,stop_id,arrival_time,departure_time,stop_sequence
                DWELL-Weekday-00_048000_1..S03R,101S,08:00:00,08:02:00,1
                DWELL-Weekday-00_048000_1..S03R,103S,08:04:00,08:04:00,2
                """);
        Path zip = TestScheduleZip.write(tempFolder.resolve("dwell.zip"), files);
        Schedule dwellSchedule = ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder));
        ArrivalBoard dwellBoard = new ArrivalBoard(dwellSchedule, new TripMatcher(dwellSchedule));

        Instant whileBoarding = Instant.parse("2026-11-23T13:01:00Z");
        List<Arrival> duringStop = dwellBoard.arrivalsAt(VAN_CORTLANDT_COMPLEX, List.of(), whileBoarding, ONE_HOUR);
        assertEquals(1, duringStop.size());
        assertEquals(TimeSource.SCHEDULED, duringStop.get(0).source());
        assertEquals(Instant.parse("2026-11-23T13:00:00Z"), duringStop.get(0).time());
        assertEquals(Instant.parse("2026-11-23T13:02:00Z"), duringStop.get(0).departureTime());

        Instant afterDeparture = Instant.parse("2026-11-23T13:02:01Z");
        List<Arrival> afterLeaving = dwellBoard.arrivalsAt(VAN_CORTLANDT_COMPLEX, List.of(), afterDeparture, ONE_HOUR);
        assertEquals(0, afterLeaving.size());
    }

    @Test
    void showsYesterdaysServiceDayTrainsAfterMidnight() {
        Instant tuesdayMidnight = Instant.parse("2026-11-24T05:00:00Z");

        List<Arrival> arrivals = board.arrivalsAt(TWO_THIRTY_EIGHT_ST_COMPLEX, List.of(), tuesdayMidnight, ONE_HOUR);

        assertEquals(1, arrivals.size());
        assertEquals(Instant.parse("2026-11-24T05:01:30Z"), arrivals.get(0).time());
        assertEquals("104", arrivals.get(0).lastStationId());
    }

    @Test
    void aLiveTrainUsesItsFeedsLastStationEvenWhenItsTimetableEndsElsewhere() {
        // LATE-Weekday-00_143900_1..S03R ends at 104S on the timetable, but the live feed ends early at 103S.
        Instant lateMonday = Instant.parse("2026-11-24T04:55:00Z");
        LiveTrip shortTurned = liveTrip("143900_1..S03R",
                new LiveStopTime("101S", Instant.parse("2026-11-24T04:59:00Z"), null),
                new LiveStopTime("103S", Instant.parse("2026-11-24T05:01:30Z"), null));

        List<Arrival> arrivals = board.arrivalsAt(VAN_CORTLANDT_COMPLEX, List.of(shortTurned), lateMonday, ONE_HOUR);

        assertEquals(1, arrivals.size());
        Arrival arrival = arrivals.get(0);
        assertEquals(TimeSource.LIVE, arrival.source());
        assertEquals("South Ferry", arrival.headsign());
        assertEquals("103", arrival.lastStationId());
    }

    @Test
    void lastStationIdIsNullWhenLiveTripEndsAtAnUnknownStop() {
        LiveTrip unknownEnd = liveTrip("069000_1..S",
                new LiveStopTime("101S", Instant.parse("2026-11-23T16:30:00Z"), null),
                new LiveStopTime("999S", Instant.parse("2026-11-23T16:35:00Z"), null));

        List<Arrival> arrivals = board.arrivalsAt(VAN_CORTLANDT_COMPLEX, List.of(unknownEnd), MONDAY_11_AM, ONE_HOUR);

        Arrival liveOnly = arrivals.get(2);
        assertEquals(TimeSource.LIVE, liveOnly.source());
        assertNull(liveOnly.lastStationId());
    }

    private static LiveTrip liveTrip(String tripId, LiveStopTime... upcomingStops) {
        return new LiveTrip(tripId, "1", MONDAY, true, List.of(upcomingStops));
    }
}
