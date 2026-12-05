package io.github.ajetli.subway.alerts;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import io.github.ajetli.subway.TestHttpServer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class AlertsFeedTest {

    @Test
    void aStalledBodyTimesOutAfterHeadersArrive() throws Exception {
        try (TestHttpServer server = TestHttpServer.stalledBody(null);
                HttpClient client = HttpClient.newHttpClient()) {
            URI url = server.url();
            AlertsFeed feed = new AlertsFeed(client, url, Duration.ofMillis(500));

            assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
                    assertThrows(IOException.class, feed::downloadJson));
        }
    }
}
