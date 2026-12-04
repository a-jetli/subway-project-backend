package io.github.ajetli.subway.alerts;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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

    public ClosedTrack downloadClosedTrack() throws IOException, InterruptedException {
        return ClosedTrackParser.parse(downloadJson());
    }

    public List<Alert> downloadAlerts() throws IOException, InterruptedException {
        return AlertParser.parse(downloadJson());
    }

    private byte[] downloadJson() throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(alertsUrl).timeout(requestTimeout).GET().build();
        HttpResponse<byte[]> response = downloadResponse(request);
        if (response.statusCode() != 200) {
            throw new IOException("Alerts download failed with HTTP status " + response.statusCode());
        }
        return response.body();
    }

    private HttpResponse<byte[]> downloadResponse(HttpRequest request) throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<byte[]>> download = httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        try {
            return download.get(requestTimeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            download.cancel(true);
            throw new IOException("Alerts download timed out", e);
        } catch (InterruptedException e) {
            download.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            throw new IOException("Alerts download failed", e.getCause());
        }
    }
}
