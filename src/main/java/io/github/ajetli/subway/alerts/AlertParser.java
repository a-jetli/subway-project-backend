package io.github.ajetli.subway.alerts;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads every alert in MTA's subway alerts feed (the JSON version). ClosedTrackParser reads only the closures. */
public class AlertParser {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private AlertParser() {
    }

    public static List<Alert> parse(byte[] alertsJson) {
        List<Alert> alerts = new ArrayList<>();
        for (JsonNode entity : JSON.readTree(alertsJson).path("entity")) {
            alerts.add(toAlert(entity));
        }
        return alerts;
    }

    private static Alert toAlert(JsonNode entity) {
        JsonNode alert = entity.path("alert");
        JsonNode mtaFields = alert.path("transit_realtime.mercury_alert");
        return new Alert(
                entity.path("id").asString(""),
                mtaFields.path("alert_type").asString(""),
                englishText(alert.path("header_text")),
                englishText(alert.path("description_text")),
                List.copyOf(routeIdsIn(alert)),
                List.copyOf(stationIdsIn(alert)),
                activePeriods(alert, mtaFields));
    }

    private static List<ActivePeriod> activePeriods(JsonNode alert, JsonNode mtaFields) {
        List<ActivePeriod> periods = new ArrayList<>();
        for (JsonNode period : alert.path("active_period")) {
            Instant start = Instant.ofEpochSecond(period.path("start").asLong(0));
            Instant end = Instant.MAX;
            if (period.has("end")) {
                end = Instant.ofEpochSecond(period.path("end").asLong());
            }
            periods.add(new ActivePeriod(start, end));
        }
        if (periods.isEmpty()) {
            // Per GTFS-realtime, an alert with no active_period applies for as long as it's in the feed.
            Instant created = Instant.ofEpochSecond(mtaFields.path("created_at").asLong(0));
            periods.add(new ActivePeriod(created, Instant.MAX));
        }
        return periods;
    }

    static Set<String> routeIdsIn(JsonNode alert) {
        Set<String> routeIds = new TreeSet<>();
        for (JsonNode informed : alert.path("informed_entity")) {
            if (informed.has("route_id")) {
                routeIds.add(informed.path("route_id").asString());
            }
        }
        return routeIds;
    }

    private static Set<String> stationIdsIn(JsonNode alert) {
        Set<String> stationIds = new TreeSet<>();
        for (JsonNode informed : alert.path("informed_entity")) {
            if (informed.has("stop_id")) {
                stationIds.add(informed.path("stop_id").asString());
            }
        }
        return stationIds;
    }

    /** The plain English text of a GTFS-realtime translated string. MTA also sends an HTML copy, which is skipped. */
    static String englishText(JsonNode translatedString) {
        for (JsonNode translation : translatedString.path("translation")) {
            if (translation.path("language").asString("").equals("en")) {
                return translation.path("text").asString("");
            }
        }
        return "";
    }
}
