package io.github.ajetli.subway.places;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Stands in for OpenStreetMap's Nominatim server in tests. Serves whatever status and JSON body a test sets,
 * and records every request's path, query string, User-Agent header, and arrival time.
 */
class FakeNominatimServer implements AutoCloseable {

    record RecordedRequest(String path, String rawQuery, String userAgent, long receivedAtNanos) {
    }

    private final HttpServer server;
    private final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile byte[] body = "[]".getBytes(StandardCharsets.UTF_8);

    FakeNominatimServer() throws IOException {
        // Port 0 lets the operating system pick any free port.
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/search", exchange -> {
            long receivedAtNanos = System.nanoTime();
            String path = exchange.getRequestURI().getPath();
            String rawQuery = exchange.getRequestURI().getRawQuery();
            String userAgent = exchange.getRequestHeaders().getFirst("User-Agent");
            requests.add(new RecordedRequest(path, rawQuery, userAgent, receivedAtNanos));

            byte[] responseBytes = body;
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, responseBytes.length);
            try (OutputStream responseBody = exchange.getResponseBody()) {
                responseBody.write(responseBytes);
            }
        });
        server.start();
    }

    URI baseUrl() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    void respondWith(int newStatus, String jsonBody) {
        status = newStatus;
        body = jsonBody.getBytes(StandardCharsets.UTF_8);
    }

    List<RecordedRequest> requests() {
        return List.copyOf(requests);
    }

    int requestCount() {
        return requests.size();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
