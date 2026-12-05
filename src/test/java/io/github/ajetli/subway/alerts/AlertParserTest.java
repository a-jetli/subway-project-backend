package io.github.ajetli.subway.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Uses real alerts saved from MTA on 2026-11-30, the same file ClosedTrackParserTest reads. */
class AlertParserTest {

    @Test
    void readsEveryAlertInTheFeed() throws Exception {
        List<Alert> alerts = AlertParser.parse(TestAlerts.readSample()).alerts();

        assertEquals(6, alerts.size());
    }

    @Test
    void readsAnAlertsTextLinesStationsAndPeriods() throws Exception {
        Alert noL = find(AlertParser.parse(TestAlerts.readSample()).alerts(), "lmm:planned_work:36192");

        assertEquals("Planned - Part Suspended", noL.type());
        assertEquals("In Brooklyn, no [L] between Broadway Junction and Livonia Av", noL.headline());
        assertEquals("", noL.description());
        assertEquals(List.of("L"), noL.routeIds());
        assertEquals(List.of("L22", "L24", "L25", "L26"), noL.stationIds());
        assertEquals(4, noL.activePeriods().size());
    }

    @Test
    void anAlertAppliesOnlyInsideOneOfItsPeriods() throws Exception {
        Alert noL = find(AlertParser.parse(TestAlerts.readSample()).alerts(), "lmm:planned_work:36192");
        ActivePeriod first = noL.activePeriods().get(0);
        ActivePeriod second = noL.activePeriods().get(1);

        assertEquals(first, noL.periodAt(first.start()).orElseThrow());
        assertTrue(noL.periodAt(first.end()).isEmpty());
        assertEquals(second, noL.periodAt(second.start().plusSeconds(60)).orElseThrow());
    }

    @Test
    void aPeriodWithNoEndLastsWhileTheAlertIsInTheFeed() throws Exception {
        Alert delays = find(AlertParser.parse(TestAlerts.readSample()).alerts(), "lmm:alert:278638:26");
        ActivePeriod period = delays.activePeriods().get(0);

        assertTrue(period.isOpenEnded());
        assertTrue(delays.periodAt(Instant.parse("2030-01-01T00:00:00Z")).isPresent());
    }

    @Test
    void aPeriodWithAnExplicitNullEndStaysOpen() {
        String json = """
                {"entity":[{"alert":{"active_period":[{"start":1,"end":null}]}}]}
                """;

        Alert alert = AlertParser.parse(json.getBytes()).alerts().get(0);

        assertTrue(alert.activePeriods().get(0).isOpenEnded());
        assertTrue(alert.periodAt(Instant.parse("2030-01-01T00:00:00Z")).isPresent());
    }

    @Test
    void anAlertWithNoPeriodsStartsWhenItWasCreatedAndUsesTheEnglishText() {
        String json = """
                {"entity":[{"id":"x","alert":{
                  "informed_entity":[{"route_id":"7","stop_id":"701"}],
                  "header_text":{"translation":[{"text":"<p>No [7]</p>","language":"en-html"},{"text":"No [7]","language":"en"}]},
                  "description_text":{"translation":[{"text":"Take the bus.","language":"en"}]},
                  "transit_realtime.mercury_alert":{"alert_type":"Suspended","created_at":1000}}}]}""";

        Alert alert = AlertParser.parse(json.getBytes()).alerts().get(0);

        assertEquals("No [7]", alert.headline());
        assertEquals("Take the bus.", alert.description());
        assertEquals(List.of(new ActivePeriod(Instant.ofEpochSecond(1000), Instant.MAX)), alert.activePeriods());
    }

    private static Alert find(List<Alert> alerts, String alertId) {
        for (Alert alert : alerts) {
            if (alert.alertId().equals(alertId)) {
                return alert;
            }
        }
        throw new AssertionError("No alert " + alertId);
    }
}
