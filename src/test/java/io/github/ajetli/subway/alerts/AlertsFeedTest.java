package io.github.ajetli.subway.alerts;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class AlertsFeedTest {

    @Test
    void aStalledBodyTimesOutAfterHeadersArrive() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        CountDownLatch releaseBody = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 100);
                exchange.getResponseBody().write(new byte[1]);
                exchange.getResponseBody().flush();
                try {
                    releaseBody.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        server.start();
        try (HttpClient client = HttpClient.newHttpClient()) {
            URI url = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            AlertsFeed feed = new AlertsFeed(client, url, Duration.ofMillis(500));

            assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
                    assertThrows(IOException.class, feed::downloadClosedTrack));
        } finally {
            releaseBody.countDown();
            server.stop(0);
            executor.shutdownNow();
            executor.close();
        }
    }
}
