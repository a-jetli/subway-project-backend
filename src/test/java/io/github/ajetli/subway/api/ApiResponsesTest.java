package io.github.ajetli.subway.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ajetli.subway.alerts.ActivePeriod;
import io.github.ajetli.subway.alerts.Alert;
import io.github.ajetli.subway.alerts.AlertsUpdater.AlertsSnapshot;
import io.github.ajetli.subway.alerts.ClosedTrack;
import io.github.ajetli.subway.arrivals.Arrival;
import io.github.ajetli.subway.arrivals.TimeSource;
import io.github.ajetli.subway.realtime.LiveFeed;
import io.github.ajetli.subway.realtime.LiveFeedSnapshot;
import io.github.ajetli.subway.realtime.LivePosition;
import io.github.ajetli.subway.realtime.LiveStopTime;
import io.github.ajetli.subway.realtime.LiveTrip;
import io.github.ajetli.subway.realtime.TrainStatus;
import io.github.ajetli.subway.realtime.TripMatcher;
import io.github.ajetli.subway.schedule.Direction;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ScheduleParser;
import io.github.ajetli.subway.schedule.StationGroups;
import io.github.ajetli.subway.schedule.TestScheduleZip;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class ApiResponsesTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 23);
    private static final Instant NOON = Instant.parse("2026-11-23T17:00:00Z");

    @TempDir
    Path tempFolder;

    private Schedule schedule;

    @BeforeEach
    void parseSchedule() throws Exception {
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), TestScheduleZip.validFiles());
        schedule = ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder));
    }

    @Test
    void listsEachComplexWithItsStationsLinesAndSignLabels() {
        List<ApiJson.Complex> complexes = ApiResponses.stations(schedule);

        assertEquals(2, complexes.size());
        ApiJson.Complex twoThirtyEighth = complexes.get(0);
        assertEquals("294", twoThirtyEighth.complexId());
        assertEquals("294", twoThirtyEighth.groupId());
        assertEquals("238 St", twoThirtyEighth.name());
        assertEquals(Set.of("1"), twoThirtyEighth.routeIds());
        ApiJson.Station station = twoThirtyEighth.stations().get(0);
        assertEquals("103", station.stationId());
        assertEquals("Van Cortlandt", station.northLabel());
        assertEquals("Manhattan", station.southLabel());
    }

    @Test
    void stationsCarryTheirGroupIdInJson() throws Exception {
        Path zip = TestScheduleZip.write(tempFolder.resolve("grouped.zip"), TestScheduleZip.validFiles());
        Schedule grouped = ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder),
                StationGroups.parse("294 293"));

        List<ApiJson.Complex> complexes = ApiResponses.stations(grouped);

        assertEquals("293+294", complexes.get(0).groupId());
        assertEquals("293+294", complexes.get(1).groupId());
        JsonMapper mapper = JsonMapper.builder().build();
        String json = mapper.writeValueAsString(complexes);
        assertTrue(json.contains("\"groupId\":\"293+294\""));
    }

    @Test
    void routesKeepTheirJsonFieldNamesAndValues() {
        JsonMapper mapper = JsonMapper.builder().build();
        String json = mapper.writeValueAsString(ApiResponses.routes(schedule));

        assertEquals("""
                [{"routeId":"1","shortName":"1","longName":"Broadway - 7 Avenue Local","color":"D82233","textColor":"FFFFFF"}]""", json);
    }

    @Test
    void arrivalsKeepTheirJsonFieldNamesAndValues() {
        Arrival liveArrival = new Arrival("1", Direction.SOUTH, "Manhattan", "South Ferry", "142", "101S",
                NOON, NOON.plusSeconds(90), TimeSource.LIVE, "live-trip", 120L);
        Arrival scheduledArrival = new Arrival("1", Direction.SOUTH, null, "South Ferry", null, "101S",
                NOON, NOON, TimeSource.SCHEDULED, "scheduled-trip", null);
        ApiJson.Arrivals response = new ApiJson.Arrivals("293", "Van Cortlandt Park-242 St", NOON,
                NOON.plusSeconds(3600), ApiResponses.arrivals(List.of(liveArrival, scheduledArrival)));
        JsonMapper mapper = JsonMapper.builder().build();
        String json = mapper.writeValueAsString(response);

        String expected = """
                {"complexId":"293","name":"Van Cortlandt Park-242 St",\
                "from":"2026-11-23T17:00:00Z","until":"2026-11-23T18:00:00Z","arrivals":[\
                {"routeId":"1","direction":"SOUTH","directionLabel":"Manhattan","headsign":"South Ferry","lastStationId":"142",\
                "platformId":"101S","time":"2026-11-23T17:00:00Z","departureTime":"2026-11-23T17:01:30Z","source":"LIVE","tripId":"live-trip","delaySeconds":120},\
                {"routeId":"1","direction":"SOUTH","directionLabel":null,"headsign":"South Ferry","lastStationId":null,\
                "platformId":"101S","time":"2026-11-23T17:00:00Z","departureTime":"2026-11-23T17:00:00Z","source":"SCHEDULED","tripId":"scheduled-trip","delaySeconds":null}]}""";
        assertEquals(expected, json);
    }

    @Test
    void aTrainStoppedAtAStationShowsTheFollowingStopAsNext() {
        LivePosition atVanCortlandt = new LivePosition("143900_1..S03R", "1", MONDAY, "101S",
                TrainStatus.STOPPED_AT, NOON, NOON, true);
        LiveTrip itsPredictions = new LiveTrip("143900_1..S03R", "1", MONDAY, true, List.of(
                new LiveStopTime("101S", null, NOON.plusSeconds(30)),
                new LiveStopTime("103S", NOON.plusSeconds(150), NOON.plusSeconds(150))));

        List<ApiJson.Train> trains = ApiResponses.trains(schedule, new TripMatcher(schedule), List.of(atVanCortlandt), List.of(itsPredictions));

        ApiJson.Train train = trains.get(0);
        assertEquals(Direction.SOUTH, train.direction());
        assertEquals("Manhattan", train.directionLabel());
        assertEquals("Van Cortlandt Park-242 St", train.stationName());
        assertEquals("293", train.complexId());
        assertEquals("238 St", train.headsign());
        assertEquals("103S", train.nextStop().stopId());
        assertEquals(NOON.plusSeconds(150), train.nextStop().time());
    }

    @Test
    void aStopTheTrainAlreadyPassedIsNeverItsNextStop() {
        // MTA's list still holds 101S, which the train passed before reaching 103S.
        List<LiveStopTime> withPassedStop = List.of(
                new LiveStopTime("101S", NOON, NOON),
                new LiveStopTime("103S", NOON.plusSeconds(150), NOON.plusSeconds(150)));
        LivePosition stoppedAt238 = new LivePosition("143900_1..S03R", "1", MONDAY, "103S",
                TrainStatus.STOPPED_AT, NOON, NOON, true);
        LivePosition headingTo238 = new LivePosition("143900_1..S03R", "1", MONDAY, "103S",
                TrainStatus.IN_TRANSIT_TO, NOON, NOON, true);
        LiveTrip itsPredictions = new LiveTrip("143900_1..S03R", "1", MONDAY, true, withPassedStop);
        TripMatcher matcher = new TripMatcher(schedule);

        ApiJson.Train stopped = ApiResponses.trains(schedule, matcher, List.of(stoppedAt238), List.of(itsPredictions)).get(0);
        ApiJson.Train moving = ApiResponses.trains(schedule, matcher, List.of(headingTo238), List.of(itsPredictions)).get(0);

        assertNull(stopped.nextStop());
        assertEquals("103S", moving.nextStop().stopId());
    }

    @Test
    void aMovingTrainCarriesTheTimetableTimesOfTheStopsItIsBetween() throws Exception {
        Schedule withMatchableTrip = scheduleWithMatchableTrip();
        LivePosition leftVanCortlandt = new LivePosition("143900_1..S03R", "1", MONDAY, "103S",
                TrainStatus.IN_TRANSIT_TO, NOON, NOON, true);
        Instant predictedArrival = Instant.parse("2026-11-24T05:02:10Z");
        LiveTrip itsPredictions = new LiveTrip("143900_1..S03R", "1", MONDAY, true, List.of(
                new LiveStopTime("103S", predictedArrival, predictedArrival)));

        List<ApiJson.Train> trains = ApiResponses.trains(withMatchableTrip, new TripMatcher(withMatchableTrip),
                List.of(leftVanCortlandt), List.of(itsPredictions));

        // The timetable says 101S at 23:59:00 Monday, then 103S at 24:01:30, which is 00:01:30 Tuesday.
        ApiJson.Train train = trains.get(0);
        assertEquals("101S", train.previousStop().stopId());
        assertEquals("Van Cortlandt Park-242 St", train.previousStop().stationName());
        assertEquals(Instant.parse("2026-11-24T04:59:00Z"), train.previousStop().scheduledDeparture());
        assertEquals("103S", train.nextStop().stopId());
        assertEquals(predictedArrival, train.nextStop().time());
        assertEquals(Instant.parse("2026-11-24T05:01:30Z"), train.nextStop().scheduledArrival());
    }

    // The shared test trip's ID can't match a live ID, so add one shaped like MTA's: live "143900_1..S03R".
    private Schedule scheduleWithMatchableTrip() throws Exception {
        Map<String, String> files = TestScheduleZip.validFiles();
        files.put("trips.txt", files.get("trips.txt") + """
                1,AFA-Weekday-00_143900_1..S03R,Weekday,South Ferry,1,1..S03R
                """);
        files.put("stop_times.txt", files.get("stop_times.txt") + """
                AFA-Weekday-00_143900_1..S03R,101S,23:59:00,23:59:00,1
                AFA-Weekday-00_143900_1..S03R,103S,24:01:30,24:01:30,2
                """);
        Path zip = TestScheduleZip.write(tempFolder.resolve("matchable.zip"), files);
        return ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder));
    }

    @Test
    void aTrainWithNoTimetableMatchHasNoPreviousStopOrScheduledArrival() {
        LivePosition unknownTrain = new LivePosition("999999_1..S03R", "1", MONDAY, "103S",
                TrainStatus.IN_TRANSIT_TO, NOON, NOON, true);
        LiveTrip itsPredictions = new LiveTrip("999999_1..S03R", "1", MONDAY, true, List.of(
                new LiveStopTime("103S", NOON, NOON)));

        List<ApiJson.Train> trains = ApiResponses.trains(schedule, new TripMatcher(schedule),
                List.of(unknownTrain), List.of(itsPredictions));

        ApiJson.Train train = trains.get(0);
        assertNull(train.previousStop());
        assertEquals("103S", train.nextStop().stopId());
        assertNull(train.nextStop().scheduledArrival());
    }

    @Test
    void aTrainNoFeedListsAnymoreStillShowsWithNoNextStop() {
        LivePosition lastSeen = new LivePosition("143900_1..S03R", "1", MONDAY, "103S",
                TrainStatus.IN_TRANSIT_TO, NOON, NOON, true);

        List<ApiJson.Train> trains = ApiResponses.trains(schedule, new TripMatcher(schedule), List.of(lastSeen), List.of());

        assertEquals(1, trains.size());
        assertNull(trains.get(0).nextStop());
        assertNull(trains.get(0).headsign());
    }

    @Test
    void flagsFeedsOverAMinuteOldOrMissingAsStale() {
        LiveFeedSnapshot fresh = new LiveFeedSnapshot(LiveFeed.G, NOON.minusSeconds(20), List.of(), List.of());
        LiveFeedSnapshot old = new LiveFeedSnapshot(LiveFeed.L, NOON.minusSeconds(90), List.of(), List.of());

        ApiJson.Status status = ApiResponses.status(Map.of(LiveFeed.G, fresh, LiveFeed.L, old), NOON);

        ApiJson.FeedStatus g = findFeed(status, "G");
        ApiJson.FeedStatus l = findFeed(status, "L");
        ApiJson.FeedStatus ace = findFeed(status, "ACE");
        assertFalse(g.stale());
        assertEquals(20L, g.ageSeconds());
        assertTrue(l.stale());
        assertTrue(ace.stale());
        assertNull(ace.feedTimestamp());
        assertTrue(status.dataMayBeStale());
    }

    private static ApiJson.FeedStatus findFeed(ApiJson.Status status, String feedName) {
        for (ApiJson.FeedStatus feed : status.feeds()) {
            if (feed.feed().equals(feedName)) {
                return feed;
            }
        }
        throw new AssertionError("No feed " + feedName);
    }

    @Test
    void alertsListOnlyThoseInEffectWithTheirStationsAsComplexes() {
        Alert inEffect = new Alert("a", "Delays", "[1] delays", "", List.of("1"),
                List.of("101", "101S", "999"), List.of(new ActivePeriod(NOON.minusSeconds(60), Instant.MAX)));
        Alert later = new Alert("b", "Planned - Suspended", "No [1]", "", List.of("1"),
                List.of(), List.of(new ActivePeriod(NOON.plusSeconds(3600), NOON.plusSeconds(7200))));
        AlertsSnapshot snapshot = new AlertsSnapshot(List.of(inEffect, later), ClosedTrack.NONE, NOON);

        ApiJson.Alerts body = ApiResponses.alerts(schedule, Optional.of(snapshot), NOON);

        assertEquals(NOON, body.downloadedAt());
        assertEquals(1, body.alerts().size());
        ApiJson.Alert alert = body.alerts().get(0);
        assertEquals("a", alert.alertId());
        // 101 and its platform 101S are one complex. 999 isn't in the schedule.
        assertEquals(List.of("293"), alert.complexIds());
        assertEquals(NOON.minusSeconds(60), alert.activeSince());
        assertNull(alert.activeUntil());
    }
}
