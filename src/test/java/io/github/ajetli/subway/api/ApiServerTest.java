package io.github.ajetli.subway.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ajetli.subway.DatabaseConfig;
import io.github.ajetli.subway.TestDatabase;
import io.github.ajetli.subway.alerts.AlertsFeed;
import io.github.ajetli.subway.alerts.AlertsUpdater;
import io.github.ajetli.subway.places.Place;
import io.github.ajetli.subway.places.PlaceCache;
import io.github.ajetli.subway.places.PlaceSearch;
import io.github.ajetli.subway.realtime.LiveFeedUpdater;
import io.github.ajetli.subway.realtime.LivePosition;
import io.github.ajetli.subway.realtime.LivePositionStore;
import io.github.ajetli.subway.realtime.TrainStatus;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ScheduleParser;
import io.github.ajetli.subway.schedule.StationGroups;
import io.github.ajetli.subway.schedule.TestScheduleZip;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPInputStream;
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
    private PlaceCache placeCache;

    @BeforeEach
    void startServer() throws Exception {
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule.zip"), TestScheduleZip.validFiles());
        schedule = ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder));
        database = TestDatabase.create();
        positionStore = new LivePositionStore(database.config());
        LiveFeedUpdater liveFeedUpdater = new LiveFeedUpdater(client, positionStore);
        placeCache = new PlaceCache(database.config());
        // No Nominatim: place search answers only from the cache, so no test ever reaches OpenStreetMap.
        server = new ApiServer(0, () -> schedule, liveFeedUpdater, positionStore, noAlertsYet(),
                new PlaceSearch(null, placeCache));
        server.start();
    }

    @AfterEach
    void stopServer() throws Exception {
        // Without Postgres, TestDatabase.create() skips the test before setup finishes, so these can still be null.
        if (server != null) {
            server.stop();
        }
        if (database != null) {
            database.close();
        }
    }

    @Test
    void stationsComeBackAsJsonThatAnySiteMayRead() throws Exception {
        HttpResponse<String> response = get("/api/stations");

        assertEquals(200, response.statusCode());
        assertEquals("*", response.headers().firstValue("Access-Control-Allow-Origin").orElseThrow());
        JsonNode complexes = jsonMapper.readTree(response.body());
        assertEquals(2, complexes.size());
        assertEquals("294", complexes.get(0).get("complexId").asString());
        assertEquals("294", complexes.get(0).get("groupId").asString());
    }

    @Test
    void groupedComplexesExposeGroupIdAndAcceptItInTrips() throws Exception {
        Map<String, String> files = TestScheduleZip.validFiles();
        files.put("stops.txt", """
                stop_id,stop_name,stop_lat,stop_lon,location_type,parent_station
                A28,34 St-Penn Station,40.752287,-73.993391,1,
                A28N,34 St-Penn Station,40.752287,-73.993391,,A28
                128,34 St-Penn Station,40.750373,-73.991057,1,
                128N,34 St-Penn Station,40.750373,-73.991057,,128
                127,Times Sq-42 St,40.75529,-73.987495,1,
                127N,Times Sq-42 St,40.75529,-73.987495,,127
                """);
        files.put("trips.txt", """
                route_id,trip_id,service_id,trip_headsign,direction_id,shape_id
                1,PENN_TO_TIMES_SQ,Weekday,Van Cortlandt,0,
                """);
        files.put("stop_times.txt", """
                trip_id,stop_id,arrival_time,departure_time,stop_sequence
                PENN_TO_TIMES_SQ,128N,23:59:00,23:59:00,1
                PENN_TO_TIMES_SQ,127N,24:01:30,24:01:30,2
                """);
        files.put("transfers.txt", "from_stop_id,to_stop_id,transfer_type,min_transfer_time\n");
        files.put("shapes.txt", "shape_id,shape_pt_sequence,shape_pt_lat,shape_pt_lon\n");
        Path zip = TestScheduleZip.write(tempFolder.resolve("penn-server.zip"), files);
        Path stationsFile = Files.writeString(tempFolder.resolve("penn-server.csv"), """
                GTFS Stop ID,Complex ID,North Direction Label,South Direction Label
                A28,164,Uptown,Downtown
                128,318,Uptown,Downtown
                127,611,Uptown,Downtown
                """);
        schedule = ScheduleParser.parse(zip, stationsFile, StationGroups.loadDefault());

        HttpResponse<String> stationsResponse = get("/api/stations");
        assertEquals(200, stationsResponse.statusCode());
        JsonNode complexes = jsonMapper.readTree(stationsResponse.body());
        assertEquals(3, complexes.size());
        int groupedCount = 0;
        for (JsonNode complex : complexes) {
            String complexId = complex.get("complexId").asString();
            String groupId = complex.get("groupId").asString();
            if (complexId.equals("164") || complexId.equals("318")) {
                assertEquals("164+318", groupId);
                groupedCount++;
            } else {
                assertEquals(complexId, groupId);
            }
        }
        assertEquals(2, groupedCount);

        HttpResponse<String> tripsResponse = get("/api/trips?from=164%2B318&to=611&leaveAt=" + MONDAY_11_PM);
        assertEquals(200, tripsResponse.statusCode());
        JsonNode journeys = jsonMapper.readTree(tripsResponse.body()).get("journeys");
        assertEquals(1, journeys.size());
        JsonNode ride = journeys.get(0).get("legs").get(0);
        assertEquals("318", ride.get("from").get("complexId").asString());
        assertEquals("611", ride.get("to").get("complexId").asString());
    }

    @Test
    void linesComeBackAsOrderedStationIdsThatAnySiteMayRead() throws Exception {
        HttpResponse<String> response = get("/api/lines");

        assertEquals(200, response.statusCode());
        assertEquals("*", response.headers().firstValue("Access-Control-Allow-Origin").orElseThrow());
        assertEquals("application/json; charset=utf-8", response.headers().firstValue("Content-Type").orElseThrow());
        assertEquals("[{\"routeId\":\"1\",\"paths\":[[\"101\",\"103\"]]}]", response.body());
    }

    @Test
    void linePathsFollowTheCurrentSchedule() throws Exception {
        assertEquals("[{\"routeId\":\"1\",\"paths\":[[\"101\",\"103\"]]}]", get("/api/lines").body());
        Map<String, String> files = TestScheduleZip.validFiles();
        files.put("stop_times.txt", """
                trip_id,stop_id,arrival_time,departure_time,stop_sequence
                LATE_NIGHT_1..S03R,101S,23:59:00,23:59:00,1
                """);
        Path zip = TestScheduleZip.write(tempFolder.resolve("updated.zip"), files);
        schedule = ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder));

        assertEquals("[{\"routeId\":\"1\",\"paths\":[[\"101\"]]}]", get("/api/lines").body());
    }

    @Test
    void tracksComeBackRoundedWithStationEndpointsAndFollowTheCurrentSchedule() throws Exception {
        HttpResponse<String> response = get("/api/tracks");

        assertEquals(200, response.statusCode());
        assertEquals("*", response.headers().firstValue("Access-Control-Allow-Origin").orElseThrow());
        assertEquals("application/json; charset=utf-8", response.headers().firstValue("Content-Type").orElseThrow());
        JsonNode tracks = jsonMapper.readTree(response.body());
        assertEquals(1, tracks.size());
        JsonNode track = tracks.get(0);
        assertEquals("[\"101\",\"103\"]", track.get("stationIds").toString());
        JsonNode points = track.get("points");
        assertTrue(points.size() >= 2);
        assertEquals("[40.88925,-73.89858]", points.get(0).toString());
        assertEquals("[40.88467,-73.90087]", points.get(points.size() - 1).toString());

        Map<String, String> withoutShapes = TestScheduleZip.validFiles();
        withoutShapes.put("shapes.txt", "shape_id,shape_pt_sequence,shape_pt_lat,shape_pt_lon\n");
        Path zip = TestScheduleZip.write(tempFolder.resolve("no-shapes.zip"), withoutShapes);
        schedule = ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder));

        assertEquals("[]", get("/api/tracks").body());
    }

    @Test
    void arrivalsForAKnownComplex() throws Exception {
        HttpResponse<String> response = get("/api/stations/293/arrivals");

        assertEquals(200, response.statusCode());
        JsonNode body = jsonMapper.readTree(response.body());
        assertEquals("Van Cortlandt Park-242 St", body.get("name").asString());
    }

    // 11 PM Monday Nov 30 2026 in New York. The test schedule's only train leaves 101 at 11:59 PM.
    private static final String MONDAY_11_PM = "2026-12-01T04:00:00Z";

    @Test
    void aTripBetweenTwoStationsListsTheRideAndItsStops() throws Exception {
        HttpResponse<String> response = get("/api/trips?from=293&to=294&leaveAt=" + MONDAY_11_PM);

        assertEquals(200, response.statusCode());
        JsonNode journey = jsonMapper.readTree(response.body()).get("journeys").get(0);
        assertEquals(1, journey.get("rides").asInt());
        JsonNode ride = journey.get("legs").get(0);
        assertEquals("RIDE", ride.get("type").asString());
        assertEquals("1", ride.get("routeId").asString());
        assertEquals("Manhattan", ride.get("directionLabel").asString());
        assertEquals("293", ride.get("from").get("complexId").asString());
        assertEquals("294", ride.get("stops").get(1).get("complexId").asString());
        assertEquals("2026-12-01T05:01:30Z", journey.get("arrival").asString());
    }

    @Test
    void aTripFromAPlaceStartsWithAWalkFromThatPlace() throws Exception {
        // About 300 m north of Van Cortlandt Park-242 St (101), so about 845 m from 238 St (294): too far to just walk.
        HttpResponse<String> response = get("/api/trips?from=40.89177,-73.89732&to=294&leaveAt=" + MONDAY_11_PM);

        assertEquals(200, response.statusCode());
        JsonNode legs = jsonMapper.readTree(response.body()).get("journeys").get(0).get("legs");
        JsonNode walk = legs.get(0);
        assertEquals("WALK", walk.get("type").asString());
        assertTrue(walk.get("from").get("stationId").isNull());
        assertEquals(40.89177, walk.get("from").get("latitude").asDouble());
        assertEquals("101", walk.get("to").get("stationId").asString());
        assertEquals("RIDE", legs.get(1).get("type").asString());
    }

    @Test
    void aPlaceWithinAWalkOfTheOtherEndIsToldToWalk() throws Exception {
        // About 520 m from 238 St (294).
        HttpResponse<String> response = get("/api/trips?from=40.8888,-73.8981&to=294&leaveAt=" + MONDAY_11_PM);

        assertEquals(400, response.statusCode());
        assertEquals("from and to are close enough to walk.", jsonMapper.readTree(response.body()).get("error").asString());
    }

    @Test
    void twoStationsCloseTogetherStillGetATrip() throws Exception {
        // 101 and 103 are about 545 m apart, one stop on the 1.
        assertEquals(200, get("/api/trips?from=293&to=294&leaveAt=" + MONDAY_11_PM).statusCode());
    }

    @Test
    void tripRequestsTheServerCantAnswerAre400WithAReason() throws Exception {
        List<String> badRequests = List.of(
                "/api/trips?from=293",
                "/api/trips?from=nope&to=294",
                "/api/trips?from=293&to=293",
                "/api/trips?from=40.8888,-73.8981&to=40.8888,-73.8981",
                "/api/trips?from=40.8888,-73.8981&to=294",
                "/api/trips?from=51.5072,-0.1276&to=294",
                "/api/trips?from=north,south&to=294",
                "/api/trips?from=293&to=294&leaveAt=tonight");

        for (String path : badRequests) {
            HttpResponse<String> response = get(path);
            assertEquals(400, response.statusCode(), path);
            assertFalse(jsonMapper.readTree(response.body()).get("error").asString().isBlank(), path);
        }
    }

    @Test
    void aPlaceSearchAnswersFromTheCache() throws Exception {
        Place empireState = new Place("Empire State Building", "Empire State Building, 350, 5th Avenue, Manhattan", 40.7484, -73.9857);
        placeCache.save("empire state building", List.of(empireState), Instant.now());

        HttpResponse<String> response = get("/api/places?q=Empire+State%20Building");

        assertEquals(200, response.statusCode());
        JsonNode place = jsonMapper.readTree(response.body()).get("places").get(0);
        assertEquals("Empire State Building", place.get("name").asString());
        assertEquals(40.7484, place.get("latitude").asDouble());
    }

    @Test
    void aPlaceSearchThatCantReachNominatimIs503() throws Exception {
        HttpResponse<String> response = get("/api/places?q=somewhere+not+cached");

        assertEquals(503, response.statusCode());
        assertEquals("Place search is turned off.", jsonMapper.readTree(response.body()).get("error").asString());
    }

    @Test
    void aPlaceSearchWithNoTextOrTooMuchIs400() throws Exception {
        assertEquals(400, get("/api/places").statusCode());
        assertEquals(400, get("/api/places?q=+++").statusCode());
        assertEquals(400, get("/api/places?q=" + "a".repeat(201)).statusCode());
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
        ApiServer serverWithoutDatabase = new ApiServer(0, () -> schedule, new LiveFeedUpdater(client, downStore), downStore,
                noAlertsYet(), null);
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
        }, new LiveFeedUpdater(client, positionStore), positionStore, noAlertsYet(), null);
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

    @Test
    void alertsAreAnEmptyListUntilTheFirstDownload() throws Exception {
        HttpResponse<String> response = get("/api/alerts");

        assertEquals(200, response.statusCode());
        assertEquals("{\"downloadedAt\":null,\"alerts\":[]}", response.body());
    }

    @Test
    void aBrowserGetsGzippedJsonAndPlainClientsGetPlainJson() throws Exception {
        String plain = get("/api/stations").body();
        URI uri = URI.create("http://127.0.0.1:" + server.port() + "/api/stations");
        HttpRequest request = HttpRequest.newBuilder(uri).header("Accept-Encoding", "gzip, deflate, br").GET().build();

        HttpResponse<byte[]> zipped = client.send(request, HttpResponse.BodyHandlers.ofByteArray());

        assertEquals("gzip", zipped.headers().firstValue("Content-Encoding").orElseThrow());
        assertEquals("Accept-Encoding", zipped.headers().firstValue("Vary").orElseThrow());
        try (GZIPInputStream unzipped = new GZIPInputStream(new ByteArrayInputStream(zipped.body()))) {
            assertEquals(plain, new String(unzipped.readAllBytes(), StandardCharsets.UTF_8));
        }
        assertTrue(get("/api/stations").headers().firstValue("Content-Encoding").isEmpty());
    }

    // Never refreshed, so it holds no alerts. ApiResponsesTest covers alerts with content.
    private AlertsUpdater noAlertsYet() {
        return new AlertsUpdater(new AlertsFeed(client));
    }

    private HttpResponse<String> get(String path) throws Exception {
        URI uri = URI.create("http://127.0.0.1:" + server.port() + path);
        HttpRequest request = HttpRequest.newBuilder(uri).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
