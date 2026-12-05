package io.github.ajetli.subway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

class TimedHttpRequestsTest {

    @Test
    void returnsResponseWithRequestedBodyType() throws Exception {
        try (TestHttpServer server = new TestHttpServer(exchange -> {
            try (exchange) {
                byte[] body = "hello".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        }); HttpClient client = HttpClient.newHttpClient()) {
            URI url = server.url();
            HttpRequest request = HttpRequest.newBuilder(url).GET().build();

            HttpResponse<String> response = TimedHttpRequests.send(
                    client,
                    request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8),
                    Duration.ofSeconds(2),
                    "Test fetch");

            assertEquals(200, response.statusCode());
            assertEquals("hello", response.body());
        }
    }

    @Test
    void stalledBodyThrowsIOExceptionWithTimeoutMessage() throws Exception {
        try (TestHttpServer server = TestHttpServer.stalledBody(null);
                HttpClient client = HttpClient.newHttpClient()) {
            URI url = server.url();
            HttpRequest request = HttpRequest.newBuilder(url).GET().build();

            IOException error = assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
                    assertThrows(IOException.class, () -> TimedHttpRequests.send(
                            client,
                            request,
                            HttpResponse.BodyHandlers.ofByteArray(),
                            Duration.ofMillis(300),
                            "Alerts download")));

            assertEquals("Alerts download timed out", error.getMessage());
            assertInstanceOf(TimeoutException.class, error.getCause());
        }
    }

    @Test
    void connectionFailureThrowsIOExceptionWithFailedMessage() throws Exception {
        int unusedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            unusedPort = socket.getLocalPort();
        }
        try (HttpClient client = HttpClient.newHttpClient()) {
            URI url = URI.create("http://127.0.0.1:" + unusedPort);
            HttpRequest request = HttpRequest.newBuilder(url).GET().build();

            IOException error = assertThrows(IOException.class, () -> TimedHttpRequests.send(
                    client,
                    request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8),
                    Duration.ofSeconds(2),
                    "Nominatim search"));

            assertEquals("Nominatim search failed", error.getMessage());
            assertNotNull(error.getCause());
        }
    }

    @Test
    void interruptedThreadThrowsInterruptedException() throws Exception {
        try (TestHttpServer server = new TestHttpServer(exchange -> {
            try (exchange) {
                try {
                    new CountDownLatch(1).await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }); HttpClient client = HttpClient.newHttpClient()) {
            URI url = server.url();
            HttpRequest request = HttpRequest.newBuilder(url).GET().build();

            Thread.currentThread().interrupt();
            try {
                assertThrows(InterruptedException.class, () -> TimedHttpRequests.send(
                        client,
                        request,
                        HttpResponse.BodyHandlers.ofByteArray(),
                        Duration.ofSeconds(5),
                        "Test fetch"));
            } finally {
                // Clear interrupt flag if assertThrows didn't consume it, so later tests stay clean.
                Thread.interrupted();
            }
        }
    }
}
