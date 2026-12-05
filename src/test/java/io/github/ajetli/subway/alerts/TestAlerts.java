package io.github.ajetli.subway.alerts;

import java.io.IOException;
import java.io.InputStream;
import tools.jackson.databind.json.JsonMapper;

public class TestAlerts {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public static byte[] readSample() throws IOException {
        try (InputStream file = TestAlerts.class.getResourceAsStream("/alerts/subway-alerts.json")) {
            return file.readAllBytes();
        }
    }

    public static String alertJson(String type, String informedFields) {
        return alertJson(type, "{" + informedFields + "}", "{\"start\":1}", null);
    }

    public static String alertJson(String type, String informedEntities, String activePeriods, String headline) {
        String header = "";
        if (headline != null) {
            header = ",\"header_text\":{\"translation\":[{\"text\":" + JSON.writeValueAsString(headline)
                    + ",\"language\":\"en\"}]}";
        }
        return "{\"entity\":[{\"id\":\"1\",\"alert\":{\"active_period\":[" + activePeriods
                + "],\"informed_entity\":[" + informedEntities + "]" + header
                + ",\"transit_realtime.mercury_alert\":{\"alert_type\":" + JSON.writeValueAsString(type) + "}}}]}";
    }
}
