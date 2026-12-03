package io.github.ajetli.subway.schedule;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/**
 * Stands in for MTA's two download servers in tests. It serves the schedule zip with whatever body and status
 * a test sets, counts those requests, and always serves the test stations file.
 */
class FakeScheduleServer implements AutoCloseable {

    private final HttpServer server;
    private volatile byte[] body = new byte[0];
    private volatile int status = 200;
    private volatile int requestCount = 0;

    FakeScheduleServer() throws IOException {
        // Port 0 lets the operating system pick any free port.
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/stations.csv", exchange -> {
            byte[] stationsBody = TestScheduleZip.STATIONS_CSV.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, stationsBody.length);
            try (OutputStream responseBody = exchange.getResponseBody()) {
                responseBody.write(stationsBody);
            }
        });
        server.createContext("/schedule.zip", exchange -> {
            requestCount++;
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream responseBody = exchange.getResponseBody()) {
                responseBody.write(body);
            }
        });
        server.start();
    }

    URI scheduleUrl() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/schedule.zip");
    }

    URI stationsUrl() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/stations.csv");
    }

    ScheduleDownloader downloaderInto(Path downloadFolder) {
        return new ScheduleDownloader(HttpClient.newHttpClient(), scheduleUrl(), stationsUrl(), downloadFolder);
    }

    void respondWith(int newStatus, byte[] newBody) {
        status = newStatus;
        body = newBody;
    }

    /** How many times the schedule zip was downloaded. */
    int requestCount() {
        return requestCount;
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
