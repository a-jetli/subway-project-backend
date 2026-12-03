package io.github.ajetli.subway.api;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.ajetli.subway.arrivals.Arrival;
import io.github.ajetli.subway.arrivals.ArrivalBoard;
import io.github.ajetli.subway.realtime.LiveFeedUpdater;
import io.github.ajetli.subway.realtime.LivePosition;
import io.github.ajetli.subway.realtime.TripMatcher;
import io.github.ajetli.subway.realtime.LivePositionStore;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.StationComplex;
import java.io.IOException;
import java.sql.SQLException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import tools.jackson.databind.json.JsonMapper;

/**
 * The HTTP API the frontend calls, on the JDK's built-in web server. Every endpoint is a GET that returns JSON.
 * The shapes are in ApiJson.
 *
 * <pre>
 * GET /api/stations                        every station complex with its per-line stations
 * GET /api/routes                          every line with its colors
 * GET /api/stations/{complexId}/arrivals   trains due in the next hour
 * GET /api/trains                          where every live train was last seen
 * GET /api/status                          how fresh each live feed is
 * </pre>
 */
public class ApiServer {

    private static final Duration ARRIVALS_LOOKAHEAD = Duration.ofMinutes(60);
    private static final String STATIONS_PATH = "/api/stations";
    private static final String ARRIVALS_SUFFIX = "/arrivals";

    private final HttpServer server;
    private final ExecutorService requestExecutor;
    private final Supplier<Schedule> currentSchedule;
    private final LiveFeedUpdater liveFeedUpdater;
    private final LivePositionStore positionStore;
    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    // Both rebuilt only when the schedule changes, because building a TripMatcher reads every trip.
    private TripMatcher tripMatcher;
    private ArrivalBoard arrivalBoard;

    /**
     * currentSchedule is a function that returns the schedule in use right now. Main passes
     * scheduleUpdater::currentSchedule, so a schedule refresh shows up here without telling the server.
     * The supplier must support concurrent requests. Port 0 picks any free port, which tests use.
     */
    public ApiServer(int port, Supplier<Schedule> currentSchedule, LiveFeedUpdater liveFeedUpdater,
                     LivePositionStore positionStore) throws IOException {
        this.currentSchedule = currentSchedule;
        this.liveFeedUpdater = liveFeedUpdater;
        this.positionStore = positionStore;
        this.server = HttpServer.create(new InetSocketAddress(port), 0);
        this.requestExecutor = Executors.newFixedThreadPool(4);
        server.setExecutor(requestExecutor);
        // "/" matches every path no other context claims, so unknown paths get a JSON 404.
        server.createContext("/", this::handle);
    }

    public void start() {
        server.start();
    }

    public void stop() {
        server.stop(0);
        requestExecutor.shutdownNow();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    void handle(HttpExchange exchange) throws IOException {
        try {
            route(exchange);
        } catch (Exception e) {
            System.err.println("API request " + exchange.getRequestURI() + " failed:");
            e.printStackTrace(System.err);
            if (exchange.getResponseCode() == -1) {
                sendJson(exchange, 500, new ApiJson.Error("Something went wrong on the server."));
            }
        } finally {
            exchange.close();
        }
    }

    private void route(HttpExchange exchange) throws Exception {
        String method = exchange.getRequestMethod();
        if (method.equals("HEAD")) {
            // JDK's HttpServer forbids writing a response body for HEAD.
            exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
            exchange.sendResponseHeaders(405, -1);
            return;
        }
        if (!method.equals("GET")) {
            sendJson(exchange, 405, new ApiJson.Error("Only GET is supported."));
            return;
        }
        String path = exchange.getRequestURI().getPath();
        Optional<String> arrivalsComplexId = arrivalsComplexId(path);
        if (path.equals(STATIONS_PATH)) {
            sendJson(exchange, 200, ApiResponses.stations(currentSchedule.get()));
        } else if (arrivalsComplexId.isPresent()) {
            sendArrivals(exchange, arrivalsComplexId.get());
        } else if (path.equals("/api/routes")) {
            sendJson(exchange, 200, ApiResponses.routes(currentSchedule.get()));
        } else if (path.equals("/api/trains")) {
            sendTrains(exchange);
        } else if (path.equals("/api/status")) {
            sendJson(exchange, 200, ApiResponses.status(liveFeedUpdater.latestSnapshots(), Instant.now()));
        } else {
            sendJson(exchange, 404, new ApiJson.Error("No such endpoint: " + path));
        }
    }

    private static Optional<String> arrivalsComplexId(String path) {
        String prefix = STATIONS_PATH + "/";
        int minimumLength = prefix.length() + ARRIVALS_SUFFIX.length() + 1;
        if (path.length() < minimumLength || !path.startsWith(prefix) || !path.endsWith(ARRIVALS_SUFFIX)) {
            return Optional.empty();
        }
        String complexId = path.substring(prefix.length(), path.length() - ARRIVALS_SUFFIX.length());
        if (complexId.contains("/")) {
            return Optional.empty();
        }
        return Optional.of(complexId);
    }

    private void sendArrivals(HttpExchange exchange, String complexId) throws IOException {
        Schedule schedule = currentSchedule.get();
        Optional<StationComplex> complex = schedule.findComplex(complexId);
        if (complex.isEmpty()) {
            sendJson(exchange, 404, new ApiJson.Error("No station with complexId " + complexId));
            return;
        }
        Instant from = Instant.now();
        List<Arrival> arrivals = boardFor(schedule)
                .arrivalsAt(complexId, liveFeedUpdater.allLiveTrips(), from, ARRIVALS_LOOKAHEAD);
        ApiJson.Arrivals body = new ApiJson.Arrivals(complexId, complex.get().name(),
                from, from.plus(ARRIVALS_LOOKAHEAD), ApiResponses.arrivals(arrivals));
        sendJson(exchange, 200, body);
    }

    private void sendTrains(HttpExchange exchange) throws Exception {
        List<LivePosition> positions = savedOrLivePositions();
        Schedule schedule = currentSchedule.get();
        List<ApiJson.Train> trains = ApiResponses.trains(schedule, matcherFor(schedule), positions,
                liveFeedUpdater.allLiveTrips());
        sendJson(exchange, 200, trains);
    }

    // The saved positions also hold trains that dropped out of the feeds in the last few minutes. If Postgres is
    // down, the trains in memory are still far better than an error.
    private List<LivePosition> savedOrLivePositions() {
        try {
            return positionStore.loadAll();
        } catch (SQLException e) {
            System.err.println("Loading saved train positions failed, answering from memory: " + e.getMessage());
            return liveFeedUpdater.allLivePositions();
        }
    }

    // Only one request rebuilds the matcher when the schedule changes.
    private synchronized TripMatcher matcherFor(Schedule schedule) {
        if (tripMatcher == null || tripMatcher.schedule() != schedule) {
            tripMatcher = new TripMatcher(schedule);
        }
        return tripMatcher;
    }

    // Only one request rebuilds the board when the schedule changes.
    private synchronized ArrivalBoard boardFor(Schedule schedule) {
        if (arrivalBoard == null || arrivalBoard.schedule() != schedule) {
            arrivalBoard = new ArrivalBoard(schedule, matcherFor(schedule));
        }
        return arrivalBoard;
    }

    private void sendJson(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] json = jsonMapper.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        // The frontend runs on a different address than this server, so the browser needs this
        // header before it lets the page read the response. The data is public, so any site may read it.
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.sendResponseHeaders(status, json.length);
        try (OutputStream responseBody = exchange.getResponseBody()) {
            responseBody.write(json);
        }
    }
}
