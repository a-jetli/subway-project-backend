package io.github.ajetli.subway.alerts;

import io.github.ajetli.subway.TimedHttpRequests;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Downloads MTA's subway alerts. They're a separate feed from the live trains. */
public class AlertsFeed {

    private static final URI ALERTS_URL =
            URI.create("https://api-endpoint.mta.info/Dataservice/mtagtfsfeeds/camsys%2Fsubway-alerts.json");
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private final HttpClient httpClient;
    private final URI alertsUrl;
    private final Duration requestTimeout;

    public AlertsFeed(HttpClient httpClient) {
        this(httpClient, ALERTS_URL, REQUEST_TIMEOUT);
    }

    AlertsFeed(HttpClient httpClient, URI alertsUrl, Duration requestTimeout) {
        this.httpClient = httpClient;
        this.alertsUrl = alertsUrl;
        this.requestTimeout = requestTimeout;
    }

    byte[] downloadJson() throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(alertsUrl).timeout(requestTimeout).GET().build();
        HttpResponse<byte[]> response = TimedHttpRequests.send(
                httpClient,
                request,
                HttpResponse.BodyHandlers.ofByteArray(),
                requestTimeout,
                "Alerts download");
        if (response.statusCode() != 200) {
            throw new IOException("Alerts download failed with HTTP status " + response.statusCode());
        }
        return response.body();
    }
}
