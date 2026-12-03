package io.github.ajetli.subway.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ajetli.subway.DatabaseConfig;
import io.github.ajetli.subway.TestDatabase;
import io.github.ajetli.subway.realtime.LiveFeedUpdater;
import io.github.ajetli.subway.realtime.LivePosition;
import io.github.ajetli.subway.realtime.LivePositionStore;
import io.github.ajetli.subway.realtime.TrainStatus;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ScheduleParser;
import io.github.ajetli.subway.schedule.TestScheduleZip;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Starts the real server on a free port, with a test schedule, a throwaway database, and no live feeds downloaded. */
class ApiServerTest {

    @TempDir
    Path tempFolder;

    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private TestDatabase database;
    private LivePositionStore positionStore;
    private ApiServer server;
    private Schedule schedule;

    @BeforeEach
    void startServer() throws Exception {
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), TestScheduleZip.validFiles());
        schedule = ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder));
        database = TestDatabase.create();
        positionStore = new LivePositionStore(database.config());
        LiveFeedUpdater liveFeedUpdater = new LiveFeedUpdater(client, positionStore);
        server = new ApiServer(0, () -> schedule, liveFeedUpdater, positionStore);
        server.start();
    }

    @AfterEach
    void stopServer() throws Exception {
        server.stop();
        database.close();
    }

    @Test
    void stationsComeBackAsJsonThatAnySiteMayRead() throws Exception {
        HttpResponse<String> response = get("/api/stations");

        assertEquals(200, response.statusCode());
        assertEquals("*", response.headers().firstValue("Access-Control-Allow-Origin").orElseThrow());
        JsonNode complexes = jsonMapper.readTree(response.body());
        assertEquals(2, complexes.size());
        assertEquals("294", complexes.get(0).get("complexId").asString());
    }

    @Test
    void arrivalsForAKnownComplex() throws Exception {
        HttpResponse<String> response = get("/api/stations/293/arrivals");

        assertEquals(200, response.statusCode());
        JsonNode body = jsonMapper.readTree(response.body());
        assertEquals("Van Cortlandt Park-242 St", body.get("name").asString());
    }

    @Test
    void anUnknownComplexIs404() throws Exception {
        HttpResponse<String> response = get("/api/stations/nope/arrivals");

        assertEquals(404, response.statusCode());
    }

    @Test
    void trainsComeFromTheSavedPositions() throws Exception {
        Instant noon = Instant.parse("2026-11-23T17:00:00Z");
        positionStore.save(List.of(new LivePosition("143900_1..S03R", "1", LocalDate.of(2026, 11, 23), "101S",
                TrainStatus.STOPPED_AT, noon, noon, true)));

        HttpResponse<String> response = get("/api/trains");

        JsonNode trains = jsonMapper.readTree(response.body());
        assertEquals(1, trains.size());
        assertEquals("Manhattan", trains.get(0).get("directionLabel").asString());
        assertEquals("STOPPED_AT", trains.get(0).get("status").asString());
        assertEquals("\"2026-11-23T17:00:00Z\"", trains.get(0).get("positionTime").toString());
    }

    @Test
    void trainsStillAnswerFromMemoryWhenTheDatabaseIsDown() throws Exception {
        // Port 1 has no Postgres, so every save and load fails the way it would if the database went down.
        LivePositionStore downStore = new LivePositionStore(new DatabaseConfig("jdbc:postgresql://127.0.0.1:1/none", "none", "none"));
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), TestScheduleZip.validFiles());
        Schedule schedule = ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder));
        ApiServer serverWithoutDatabase = new ApiServer(0, () -> schedule, new LiveFeedUpdater(client, downStore), downStore);
        serverWithoutDatabase.start();
        try {
            HttpResponse<String> response = client.send(HttpRequest.newBuilder(
                    URI.create("http://localhost:" + serverWithoutDatabase.port() + "/api/trains")).build(),
                    HttpResponse.BodyHandlers.ofString());

            assertEquals(200, response.statusCode());
            assertEquals(0, jsonMapper.readTree(response.body()).size());
        } finally {
            serverWithoutDatabase.stop();
        }
    }

    @Test
    void routesAndStatusAnswer() throws Exception {
        assertEquals(200, get("/api/routes").statusCode());
        assertEquals(200, get("/api/status").statusCode());
    }

    @Test
    void aBlockedRequestDoesNotBlockStatusAndWorkersStopWithTheServer() throws Exception {
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch releaseRequest = new CountDownLatch(1);
        AtomicReference<Thread> requestThread = new AtomicReference<>();
        ApiServer concurrentServer = new ApiServer(0, () -> {
            requestThread.set(Thread.currentThread());
            requestStarted.countDown();
            try {
                if (!releaseRequest.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Test did not release the request");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(exception);
            }
            return schedule;
        }, new LiveFeedUpdater(client, positionStore), positionStore);
        concurrentServer.start();
        URI routesUri = URI.create("http://127.0.0.1:" + concurrentServer.port() + "/api/routes");
        var blockedResponse = client.sendAsync(HttpRequest.newBuilder(routesUri).build(),
                HttpResponse.BodyHandlers.ofString());
        try {
            assertTrue(requestStarted.await(2, TimeUnit.SECONDS));
            URI statusUri = URI.create("http://127.0.0.1:" + concurrentServer.port() + "/api/status");
            HttpRequest statusRequest = HttpRequest.newBuilder(statusUri).timeout(Duration.ofSeconds(2)).build();
            HttpResponse<String> response = client.send(statusRequest, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            releaseRequest.countDown();
            assertEquals(200, blockedResponse.get(2, TimeUnit.SECONDS).statusCode());
        } finally {
            releaseRequest.countDown();
            concurrentServer.stop();
        }
        Thread worker = requestThread.get();
        worker.join(Duration.ofSeconds(2));
        assertFalse(worker.isAlive());
    }

    @Test
    void anUnknownPathIs404() throws Exception {
        assertEquals(404, get("/api/nothing-here").statusCode());
    }

    @Test
    void malformedArrivalsPathsAre404() throws Exception {
        for (String path : List.of("/api/stations/arrivals", "/api/stations//arrivals", "/api/stations/293/extra/arrivals")) {
            HttpResponse<String> response = get(path);
            assertEquals(404, response.statusCode(), path);
            JsonNode body = jsonMapper.readTree(response.body());
            assertEquals("No such endpoint: " + path, body.get("error").asString(), path);
        }
    }

    @Test
    void aHeadRequestGets405WithNoBodyAndLogsNoError() throws Exception {
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream originalErr = System.err;
        HttpResponse<String> response;
        try (PrintStream capturedErr = new PrintStream(errBytes, true, StandardCharsets.UTF_8)) {
            System.setErr(capturedErr);
            URI uri = URI.create("http://127.0.0.1:" + server.port() + "/api/stations");
            HttpRequest request = HttpRequest.newBuilder(uri).HEAD().build();
            response = client.send(request, HttpResponse.BodyHandlers.ofString());
        } finally {
            System.setErr(originalErr);
        }

        assertEquals(405, response.statusCode());
        assertEquals("", response.body());
        assertEquals("", errBytes.toString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> get(String path) throws Exception {
        URI uri = URI.create("http://127.0.0.1:" + server.port() + path);
        HttpRequest request = HttpRequest.newBuilder(uri).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
