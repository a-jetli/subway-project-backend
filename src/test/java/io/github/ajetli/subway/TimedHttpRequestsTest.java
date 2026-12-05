package io.github.ajetli.subway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

class TimedHttpRequestsTest {

    @Test
    void returnsResponseWithRequestedBodyType() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                byte[] body = "hello".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try (HttpClient client = HttpClient.newHttpClient()) {
            URI url = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            HttpRequest request = HttpRequest.newBuilder(url).GET().build();

            HttpResponse<String> response = TimedHttpRequests.send(
                    client,
                    request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8),
                    Duration.ofSeconds(2),
                    "Test fetch");

            assertEquals(200, response.statusCode());
            assertEquals("hello", response.body());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stalledBodyThrowsIOExceptionWithTimeoutMessage() throws Exception {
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
        } finally {
            releaseBody.countDown();
            server.stop(0);
            executor.shutdownNow();
            executor.close();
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
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        CountDownLatch releaseServer = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            try (exchange) {
                try {
                    releaseServer.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        server.start();
        try (HttpClient client = HttpClient.newHttpClient()) {
            URI url = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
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
        } finally {
            releaseServer.countDown();
            server.stop(0);
            executor.shutdownNow();
            executor.close();
        }
    }
}
