package io.github.ajetli.subway.api;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.ajetli.subway.alerts.AlertsUpdater;
import io.github.ajetli.subway.alerts.AlertsUpdater.AlertsSnapshot;
import io.github.ajetli.subway.alerts.ClosedTrack;
import io.github.ajetli.subway.arrivals.Arrival;
import io.github.ajetli.subway.arrivals.ArrivalBoard;
import io.github.ajetli.subway.places.Place;
import io.github.ajetli.subway.places.PlaceSearch;
import io.github.ajetli.subway.places.PlaceSearchUnavailableException;
import io.github.ajetli.subway.realtime.LiveFeedUpdater;
import io.github.ajetli.subway.realtime.LivePosition;
import io.github.ajetli.subway.realtime.TripMatcher;
import io.github.ajetli.subway.realtime.LivePositionStore;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.StationComplex;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.sql.SQLException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import java.util.zip.GZIPOutputStream;
import tools.jackson.databind.json.JsonMapper;

/**
 * The HTTP API the frontend calls, on the JDK's built-in web server. Every endpoint is a GET that returns JSON.
 * The shapes are in ApiJson.
 *
 * <pre>
 * GET /api/stations                        every station complex with its per-line stations
 * GET /api/routes                          every line with its colors
 * GET /api/lines                           every line's ordered station paths
 * GET /api/tracks                          one track curve per pair of neighboring stations
 * GET /api/stations/{complexId}/arrivals   trains due in the next hour
 * GET /api/trains                          where every live train was last seen
 * GET /api/status                          how fresh each live feed is
 * GET /api/alerts                          MTA's alerts in effect now
 * GET /api/trips?from=&amp;to=&amp;leaveAt=           ways to get from one station or place to another
 * GET /api/places?q=                       places matching typed text, through Nominatim, cached
 * </pre>
 */
public class ApiServer {

    private static final Duration ARRIVALS_LOOKAHEAD = Duration.ofMinutes(60);
    private static final String STATIONS_PATH = "/api/stations";
    private static final String ARRIVALS_SUFFIX = "/arrivals";
    private static final int LONGEST_PLACE_SEARCH = 200;

    private final HttpServer server;
    private final ExecutorService requestExecutor;
    private final Supplier<Schedule> currentSchedule;
    private final LiveFeedUpdater liveFeedUpdater;
    private final LivePositionStore positionStore;
    private final AlertsUpdater alertsUpdater;
    private final PlaceSearch placeSearch;
    private final String allowedOrigin;
    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    // Rebuilt only when the schedule changes, because the matcher and line paths read every trip.
    private TripMatcher tripMatcher;
    private ArrivalBoard arrivalBoard;
    private Schedule linesSchedule;
    private List<ApiJson.Line> lines;
    private Schedule tracksSchedule;
    private List<ApiJson.Track> tracks;
    private TripSearch tripSearch;

    /**
     * currentSchedule is a function that returns the schedule in use right now. Main passes
     * scheduleUpdater::currentSchedule, so a schedule refresh shows up here without telling the server.
     * The supplier must support concurrent requests. Port 0 picks any free port, which tests use.
     */
    public ApiServer(int port, Supplier<Schedule> currentSchedule, LiveFeedUpdater liveFeedUpdater,
                     LivePositionStore positionStore, AlertsUpdater alertsUpdater, PlaceSearch placeSearch,
                     String allowedOrigin) throws IOException {
        this.currentSchedule = currentSchedule;
        this.liveFeedUpdater = liveFeedUpdater;
        this.positionStore = positionStore;
        this.alertsUpdater = alertsUpdater;
        this.placeSearch = placeSearch;
        this.allowedOrigin = allowedOrigin;
        this.server = HttpServer.create(new InetSocketAddress(port), 0);
        // Two, so one slow request (Postgres, or a place search waiting on Nominatim) can't hold up the rest.
        this.requestExecutor = Executors.newFixedThreadPool(2);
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
        boolean interrupted = false;
        try {
            route(exchange);
        } catch (BadRequestException e) {
            sendJson(exchange, 400, new ApiJson.Error(e.getMessage()));
        } catch (Exception e) {
            interrupted = e instanceof InterruptedException;
            System.err.println("API request " + exchange.getRequestURI() + " failed:");
            e.printStackTrace(System.err);
            if (exchange.getResponseCode() == -1) {
                sendJson(exchange, 500, new ApiJson.Error("Something went wrong on the server."));
            }
        } finally {
            exchange.close();
            // Restored only after the reply: with the flag set, the socket write fails and the client gets nothing.
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void route(HttpExchange exchange) throws Exception {
        String method = exchange.getRequestMethod();
        if (method.equals("HEAD")) {
            // JDK's HttpServer forbids writing a response body for HEAD.
            exchange.getResponseHeaders().set("Access-Control-Allow-Origin", allowedOrigin);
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
        } else if (path.equals("/api/lines")) {
            sendJson(exchange, 200, linesFor(currentSchedule.get()));
        } else if (path.equals("/api/tracks")) {
            sendJson(exchange, 200, tracksFor(currentSchedule.get()));
        } else if (path.equals("/api/trains")) {
            sendTrains(exchange);
        } else if (path.equals("/api/status")) {
            sendJson(exchange, 200, ApiResponses.status(liveFeedUpdater.latestSnapshots(), Instant.now()));
        } else if (path.equals("/api/alerts")) {
            sendJson(exchange, 200, ApiResponses.alerts(currentSchedule.get(), alertsUpdater.latest(), Instant.now()));
        } else if (path.equals("/api/trips")) {
            sendTrip(exchange);
        } else if (path.equals("/api/places")) {
            sendPlaces(exchange);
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

    private void sendTrip(HttpExchange exchange) throws IOException, BadRequestException {
        Map<String, String> query = queryParameters(exchange.getRequestURI());
        Instant leaveAt = parseLeaveAt(query.get("leaveAt"));
        // Until the first alerts download arrives, nothing is known to be closed.
        ClosedTrack closedTrack = ClosedTrack.NONE;
        Optional<AlertsSnapshot> alerts = alertsUpdater.latest();
        if (alerts.isPresent()) {
            closedTrack = alerts.get().closedTrack();
        }
        TripSearch search = tripSearchFor(currentSchedule.get());
        sendJson(exchange, 200, search.plan(query.get("from"), query.get("to"), leaveAt, closedTrack));
    }

    private void sendPlaces(HttpExchange exchange) throws IOException, BadRequestException, InterruptedException {
        String text = queryParameters(exchange.getRequestURI()).get("q");
        if (text == null || text.isBlank()) {
            throw new BadRequestException("q is missing. Type a place, like Empire State Building.");
        }
        if (text.length() > LONGEST_PLACE_SEARCH) {
            throw new BadRequestException("q is too long. Keep it under " + LONGEST_PLACE_SEARCH + " characters.");
        }
        List<Place> found;
        try {
            found = placeSearch.search(text);
        } catch (PlaceSearchUnavailableException e) {
            sendJson(exchange, 503, new ApiJson.Error(e.getMessage()));
            return;
        }
        List<ApiJson.Place> places = new ArrayList<>();
        for (Place place : found) {
            places.add(new ApiJson.Place(place.name(), place.label(), place.latitude(), place.longitude()));
        }
        sendJson(exchange, 200, new ApiJson.Places(places));
    }

    private static Instant parseLeaveAt(String text) throws BadRequestException {
        if (text == null || text.isBlank()) {
            return Instant.now();
        }
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException e) {
            throw new BadRequestException("leaveAt must be a time like 2026-12-04T18:30:00Z.");
        }
    }

    /** The part of a URL after "?", like from=611&to=40.7,-73.9, as names and decoded values. */
    static Map<String, String> queryParameters(URI uri) {
        Map<String, String> parameters = new HashMap<>();
        String rawQuery = uri.getRawQuery();
        if (rawQuery == null) {
            return parameters;
        }
        for (String pair : rawQuery.split("&")) {
            int equalsAt = pair.indexOf('=');
            String name = pair;
            String value = "";
            if (equalsAt >= 0) {
                name = pair.substring(0, equalsAt);
                value = pair.substring(equalsAt + 1);
            }
            parameters.put(URLDecoder.decode(name, StandardCharsets.UTF_8), URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return parameters;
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

    // Only one request rebuilds the planner's network when the schedule changes.
    private synchronized TripSearch tripSearchFor(Schedule schedule) {
        if (tripSearch == null || tripSearch.schedule() != schedule) {
            tripSearch = new TripSearch(schedule);
        }
        return tripSearch;
    }

    private synchronized List<ApiJson.Line> linesFor(Schedule schedule) {
        if (linesSchedule != schedule) {
            lines = ApiResponses.lines(schedule);
            linesSchedule = schedule;
        }
        return lines;
    }

    private synchronized List<ApiJson.Track> tracksFor(Schedule schedule) {
        if (tracksSchedule != schedule) {
            tracks = ApiResponses.tracks(schedule);
            tracksSchedule = schedule;
        }
        return tracks;
    }

    private void sendJson(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] json = jsonMapper.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        // The frontend runs on a different address than this server, so the browser needs this header before it
        // lets the page read the response. Deployed, it names only our frontend, so other websites can't use
        // /api/places as a free Nominatim proxy from their visitors' browsers.
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", allowedOrigin);
        // Caches between us and the browser must keep the gzipped and plain copies apart.
        exchange.getResponseHeaders().set("Vary", "Accept-Encoding");
        byte[] responseBytes = json;
        if (acceptsGzip(exchange)) {
            // JSON shrinks about 90%. /api/trains, polled every 15 seconds, goes from about 330 kB to 23 kB.
            responseBytes = gzip(json);
            exchange.getResponseHeaders().set("Content-Encoding", "gzip");
        }
        exchange.sendResponseHeaders(status, responseBytes.length);
        try (OutputStream responseBody = exchange.getResponseBody()) {
            responseBody.write(responseBytes);
        }
    }

    // Every browser sends "Accept-Encoding: gzip". Plain clients like curl don't, unless asked, and get plain JSON.
    private static boolean acceptsGzip(HttpExchange exchange) {
        List<String> acceptedEncodings = exchange.getRequestHeaders().get("Accept-Encoding");
        if (acceptedEncodings == null) {
            return false;
        }
        for (String encodings : acceptedEncodings) {
            if (encodings.toLowerCase().contains("gzip")) {
                return true;
            }
        }
        return false;
    }

    private static byte[] gzip(byte[] plain) throws IOException {
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzipStream = new GZIPOutputStream(compressed)) {
            gzipStream.write(plain);
        }
        return compressed.toByteArray();
    }
}
