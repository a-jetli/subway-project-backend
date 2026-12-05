package io.github.ajetli.subway.alerts;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads the alerts and closed track from one MTA subway alerts download. */
public class AlertParser {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private AlertParser() {
    }

    /** The alerts and the track they close, read in one pass over the feed. */
    public record ParsedAlerts(List<Alert> alerts, ClosedTrack closedTrack) {

        public ParsedAlerts {
            alerts = List.copyOf(alerts);
        }
    }

    public static ParsedAlerts parse(byte[] alertsJson) {
        List<Alert> alerts = new ArrayList<>();
        List<Closure> closures = new ArrayList<>();
        for (JsonNode entity : JSON.readTree(alertsJson).path("entity")) {
            List<ActivePeriod> periods = activePeriods(entity.path("alert"));
            Alert alert = toAlert(entity, periods);
            alerts.add(alert);
            ClosedTrackParser.addClosures(entity.path("alert"), alert.type(), alert.headline(),
                    alert.routeIds(), periods, closures);
        }
        return new ParsedAlerts(alerts, new ClosedTrack(closures));
    }

    private static Alert toAlert(JsonNode entity, List<ActivePeriod> periods) {
        JsonNode alert = entity.path("alert");
        JsonNode mtaFields = alert.path("transit_realtime.mercury_alert");
        if (periods.isEmpty()) {
            // Per GTFS-realtime, an alert with no active_period applies for as long as it's in the feed.
            Instant created = Instant.ofEpochSecond(mtaFields.path("created_at").asLong(0));
            periods = List.of(new ActivePeriod(created, Instant.MAX));
        }
        return new Alert(
                entity.path("id").asString(""),
                mtaFields.path("alert_type").asString(""),
                englishText(alert.path("header_text")),
                englishText(alert.path("description_text")),
                List.copyOf(idsIn(alert, "route_id")),
                List.copyOf(idsIn(alert, "stop_id")),
                periods);
    }

    private static List<ActivePeriod> activePeriods(JsonNode alert) {
        List<ActivePeriod> periods = new ArrayList<>();
        for (JsonNode period : alert.path("active_period")) {
            Instant start = Instant.ofEpochSecond(period.path("start").asLong(0));
            Instant end = Instant.MAX;
            if (period.hasNonNull("end")) {
                end = Instant.ofEpochSecond(period.path("end").asLong());
            }
            periods.add(new ActivePeriod(start, end));
        }
        return periods;
    }

    private static Set<String> idsIn(JsonNode alert, String field) {
        Set<String> ids = new TreeSet<>();
        for (JsonNode informed : alert.path("informed_entity")) {
            if (informed.has(field)) {
                ids.add(informed.path(field).asString());
            }
        }
        return ids;
    }

    /** The plain English text of a GTFS-realtime translated string. MTA also sends an HTML copy, which is skipped. */
    private static String englishText(JsonNode translatedString) {
        for (JsonNode translation : translatedString.path("translation")) {
            if (translation.path("language").asString("").equals("en")) {
                return translation.path("text").asString("");
            }
        }
        return "";
    }
}
