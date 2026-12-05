package io.github.ajetli.subway.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ajetli.subway.schedule.Direction;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Uses real alerts saved from MTA on 2026-11-30. */
class ClosedTrackParserTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    // Saturday Dec 5 2026, noon in New York: the 4 and the C are closed, the L part closure is on weekdays.
    private static final long SATURDAY_NOON = Instant.parse("2026-12-05T17:00:00Z").getEpochSecond();

    @Test
    void closesTheStretchButNotTheWayInFromOutside() throws Exception {
        // No 4 between 161 St (414) and Woodlawn (401). MTA describes it twice that weekend: this alert lists
        // 161 St for northbound only, lmm:planned_work:36698 lists it for both. Trains still end at 161 St.
        for (String alertId : List.of("lmm:planned_work:36214", "lmm:planned_work:36698")) {
            ClosedTrack closedTrack = AlertParser.parse(onlyAlert(alertId)).closedTrack();
            long time = firstMinuteOf(alertId) + 3600;

            assertTrue(closedTrack.blocks("4", Direction.NORTH, "414", "413", time), alertId);
            assertTrue(closedTrack.blocks("4", Direction.SOUTH, "413", "414", time), alertId);
            assertFalse(closedTrack.blocks("4", Direction.NORTH, "415", "414", time), alertId);
            assertFalse(closedTrack.blocks("4", Direction.SOUTH, "414", "415", time), alertId);
        }
    }

    @Test
    void aStationClosedInOneDirectionStaysOpenInTheOther() throws Exception {
        // No L between Broadway Junction (L22, southbound closed) and Livonia Av (L26, northbound closed).
        ClosedTrack closedTrack = AlertParser.parse(onlyAlert("lmm:planned_work:36192")).closedTrack();
        long wednesdayNoon = Instant.parse("2026-12-02T17:00:00Z").getEpochSecond();

        assertTrue(closedTrack.blocks("L", Direction.SOUTH, "L22", "L24", wednesdayNoon));
        assertFalse(closedTrack.blocks("L", Direction.SOUTH, "L26", "L27", wednesdayNoon));
        assertFalse(closedTrack.blocks("L", Direction.NORTH, "L22", "L21", wednesdayNoon));
    }

    @Test
    void partOfALineCanBeClosedInOneDirection() throws Exception {
        String northbound = TestAlerts.alertJson("Part Suspended",
                "\"route_id\":\"L\",\"stop_id\":\"L24\",\"direction_id\":0},{\"route_id\":\"L\",\"stop_id\":\"L25\",\"direction_id\":0");
        ClosedTrack closedTrack = AlertParser.parse(northbound.getBytes()).closedTrack();

        assertTrue(closedTrack.blocks("L", Direction.NORTH, "L25", "L24", SATURDAY_NOON));
        assertFalse(closedTrack.blocks("L", Direction.SOUTH, "L24", "L25", SATURDAY_NOON));
    }

    @Test
    void aSingleListedStationIsCutOff() throws Exception {
        String oneStation = TestAlerts.alertJson("Planned - Part Suspended", "\"route_id\":\"7\",\"stop_id\":\"701\"");
        ClosedTrack closedTrack = AlertParser.parse(oneStation.getBytes()).closedTrack();

        assertTrue(closedTrack.blocks("7", Direction.SOUTH, "701", "702", SATURDAY_NOON));
        assertTrue(closedTrack.blocks("7", Direction.NORTH, "702", "701", SATURDAY_NOON));
        assertFalse(closedTrack.blocks("7", Direction.NORTH, "705", "702", SATURDAY_NOON));
    }

    @Test
    void aSingleListedStationRespectsItsDirection() throws Exception {
        String oneDirection = TestAlerts.alertJson("Part Suspended", "\"route_id\":\"7\",\"stop_id\":\"701\",\"direction_id\":0");
        ClosedTrack closedTrack = AlertParser.parse(oneDirection.getBytes()).closedTrack();

        assertTrue(closedTrack.blocks("7", Direction.NORTH, "702", "701", SATURDAY_NOON));
        assertTrue(closedTrack.blocks("7", Direction.NORTH, "701", "702", SATURDAY_NOON));
        assertFalse(closedTrack.blocks("7", Direction.SOUTH, "701", "702", SATURDAY_NOON));
        assertFalse(closedTrack.blocks("7", Direction.SOUTH, "702", "701", SATURDAY_NOON));
    }

    @Test
    void blocksOnlyTheAlertsOwnLine() throws Exception {
        ClosedTrack closedTrack = AlertParser.parse(TestAlerts.readSample()).closedTrack();

        assertTrue(closedTrack.blocks("C", Direction.SOUTH, "A24", "A25", SATURDAY_NOON));
        assertFalse(closedTrack.blocks("A", Direction.SOUTH, "A24", "A25", SATURDAY_NOON));
    }

    @Test
    void blocksOnlyWhileTheAlertIsActive() throws Exception {
        ClosedTrack closedTrack = AlertParser.parse(TestAlerts.readSample()).closedTrack();
        long wednesdayNoon = Instant.parse("2026-12-02T17:00:00Z").getEpochSecond();

        assertTrue(closedTrack.blocks("L", Direction.SOUTH, "L24", "L25", wednesdayNoon));
        assertFalse(closedTrack.blocks("L", Direction.SOUTH, "L24", "L25", SATURDAY_NOON));
    }

    @Test
    void delaysDoNotCloseAnything() throws Exception {
        String delay = TestAlerts.alertJson("Delays", "\"route_id\":\"E\"");

        assertFalse(AlertParser.parse(delay.getBytes()).closedTrack().blocks("E", Direction.NORTH, "A25", "A24", SATURDAY_NOON));
    }

    @Test
    void aSuspendedLineWithNoStopsListedIsClosedEverywhereButAPartIsNot() throws Exception {
        String whole = TestAlerts.alertJson("Suspended", "\"route_id\":\"E\"");
        String part = TestAlerts.alertJson("Part Suspended", "\"route_id\":\"E\"");

        assertTrue(AlertParser.parse(whole.getBytes()).closedTrack().blocks("E", Direction.NORTH, "A25", "A24", SATURDAY_NOON));
        // We can't tell which part, and blocking the whole line would close open track.
        ClosedTrack partClosedTrack = AlertParser.parse(part.getBytes()).closedTrack();
        assertTrue(partClosedTrack.isEmpty());
        assertFalse(partClosedTrack.hasClosuresOn("E"));
        assertFalse(partClosedTrack.blocks("E", Direction.NORTH, "A25", "A24", SATURDAY_NOON));
    }

    @Test
    void aClosureInOneDirectionLeavesTheOtherOpen() throws Exception {
        String southbound = TestAlerts.alertJson("Suspended", "\"route_id\":\"E\",\"direction_id\":1");
        ClosedTrack closedTrack = AlertParser.parse(southbound.getBytes()).closedTrack();

        assertTrue(closedTrack.blocks("E", Direction.SOUTH, "A24", "A25", SATURDAY_NOON));
        assertFalse(closedTrack.blocks("E", Direction.NORTH, "A25", "A24", SATURDAY_NOON));
    }

    @Test
    void keepsMtasTextForTheRider() throws Exception {
        ClosedTrack closedTrack = AlertParser.parse(TestAlerts.readSample()).closedTrack();

        List<String> texts = closedTrack.reasonsBlocked("C", Direction.SOUTH, "A24", "A25", SATURDAY_NOON);

        assertEquals(List.of("[C] is suspended - take [A][F]"), texts);
    }

    @Test
    void anAlertWithNoActivePeriodIsActive() throws Exception {
        String missingPeriod = """
                {"entity":[{"id":"1","alert":{"informed_entity":[{"route_id":"E"}],
                "transit_realtime.mercury_alert":{"alert_type":"Suspended","created_at":1000}}}]}
                """;
        String emptyPeriod = """
                {"entity":[{"id":"1","alert":{"active_period":[],"informed_entity":[{"route_id":"E"}],
                "transit_realtime.mercury_alert":{"alert_type":"Suspended","created_at":1000}}}]}
                """;

        assertTrue(AlertParser.parse(missingPeriod.getBytes()).closedTrack().blocks("E", Direction.NORTH, "A25", "A24", SATURDAY_NOON));
        assertTrue(AlertParser.parse(emptyPeriod.getBytes()).closedTrack().blocks("E", Direction.NORTH, "A25", "A24", SATURDAY_NOON));
    }

    @Test
    void aClosureWithNoPeriodsAppliesBeforeTheAlertWasCreated() {
        String json = """
                {"entity":[{"alert":{"informed_entity":[{"route_id":"E"}],
                "transit_realtime.mercury_alert":{"alert_type":"Suspended","created_at":1000}}}]}
                """;

        ClosedTrack closedTrack = AlertParser.parse(json.getBytes()).closedTrack();

        assertTrue(closedTrack.blocks("E", Direction.NORTH, "A25", "A24", 500));
        assertFalse(AlertParser.parse(json.getBytes()).alerts().get(0).periodAt(Instant.ofEpochSecond(500)).isPresent());
    }

    private static byte[] onlyAlert(String alertId) throws Exception {
        for (JsonNode entity : JSON.readTree(TestAlerts.readSample()).path("entity")) {
            if (entity.path("id").asString().equals(alertId)) {
                return ("{\"entity\":[" + entity + "]}").getBytes();
            }
        }
        throw new AssertionError("The fixture has no " + alertId);
    }

    private static long firstMinuteOf(String alertId) throws Exception {
        return JSON.readTree(onlyAlert(alertId)).at("/entity/0/alert/active_period/0/start").asLong();
    }
}
