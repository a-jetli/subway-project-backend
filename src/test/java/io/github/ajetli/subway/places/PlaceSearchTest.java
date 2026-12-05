package io.github.ajetli.subway.places;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ajetli.subway.DatabaseConfig;
import io.github.ajetli.subway.TestDatabase;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PlaceSearchTest {

    private static final String EMPIRE_STATE_JSON = """
            [
              {
                "name": "Empire State Building",
                "display_name": "Empire State Building, 350 5th Ave, New York",
                "lat": "40.74844",
                "lon": "-73.98566"
              }
            ]
            """;

    private static final Place EMPIRE_STATE =
            new Place("Empire State Building", "Empire State Building, 350 5th Ave, New York", 40.74844, -73.98566);

    private TestDatabase database;
    private FakeNominatimServer server;
    private HttpClient httpClient;
    private PlaceCache cache;
    private PlaceSearch placeSearch;

    @BeforeEach
    void setUp() throws Exception {
        database = TestDatabase.create();
        server = new FakeNominatimServer();
        httpClient = HttpClient.newHttpClient();
        cache = new PlaceCache(database.config());
        NominatimClient client = new NominatimClient(httpClient, server.baseUrl());
        placeSearch = new PlaceSearch(client, cache);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (httpClient != null) {
            httpClient.close();
        }
        if (server != null) {
            server.close();
        }
        // Without Postgres, TestDatabase.create() skips the test before setup finishes, so this can still be null.
        if (database != null) {
            database.close();
        }
    }

    @Test
    void normalizesCaseAndWhitespace() {
        assertEquals("empire state building", PlaceSearch.normalize("  Empire   STATE\tbuilding \n"));
    }

    @Test
    void cachedNormalizedQueryMakesNoSecondRequest() throws Exception {
        server.respondWith(200, EMPIRE_STATE_JSON);

        List<Place> first = placeSearch.search("empire state building");
        List<Place> second = placeSearch.search("  Empire   STATE building ");

        assertEquals(List.of(EMPIRE_STATE), first);
        assertEquals(List.of(EMPIRE_STATE), second);
        assertEquals(1, server.requestCount());
    }

    @Test
    void cachesEmptyResultsSoRepeatMissesDoNotHitNominatimAgain() throws Exception {
        server.respondWith(200, "[]");

        assertEquals(List.of(), placeSearch.search("nowhere in nyc"));
        assertEquals(List.of(), placeSearch.search("NOWHERE   in NYC"));
        assertEquals(1, server.requestCount());
    }

    @Test
    void disabledSearchThrowsOnMissButStillAnswersFromCache() throws Exception {
        server.respondWith(200, EMPIRE_STATE_JSON);
        placeSearch.search("empire state building");

        PlaceSearch turnedOff = new PlaceSearch(null, cache);

        assertEquals(List.of(EMPIRE_STATE), turnedOff.search("Empire State Building"));
        PlaceSearchUnavailableException error = assertThrows(
                PlaceSearchUnavailableException.class,
                () -> turnedOff.search("central park"));
        assertEquals("Place search is turned off.", error.getMessage());
    }

    @Test
    void twoBackToBackMissesAreAtLeastOneSecondApartAtTheServer() throws Exception {
        server.respondWith(200, EMPIRE_STATE_JSON);

        placeSearch.search("empire state building");
        placeSearch.search("central park");

        assertEquals(2, server.requestCount());
        long firstNanos = server.requests().get(0).receivedAtNanos();
        long secondNanos = server.requests().get(1).receivedAtNanos();
        long gapNanos = secondNanos - firstNanos;
        assertTrue(gapNanos >= Duration.ofSeconds(1).toNanos(),
                "Expected at least 1 second between Nominatim calls, got " + (gapNanos / 1_000_000) + " ms");
    }

    @Test
    void nominatimFailureThrowsUnavailableAndCachesNothing() throws Exception {
        server.respondWith(500, "error");

        PlaceSearchUnavailableException error = assertThrows(
                PlaceSearchUnavailableException.class,
                () -> placeSearch.search("empire state building"));

        assertEquals("Place search isn't working right now.", error.getMessage());
        assertEquals(0, database.countRows("place_searches"));
    }

    @Test
    void carriesOnWithoutCacheWhenPostgresFails() throws Exception {
        server.respondWith(200, EMPIRE_STATE_JSON);
        DatabaseConfig unreachableDatabase = new DatabaseConfig(
                "jdbc:postgresql://127.0.0.1:1/subway?connectTimeout=1", "subway", "subway_local");
        PlaceSearch searchWithBrokenCache = new PlaceSearch(
                new NominatimClient(httpClient, server.baseUrl()),
                new PlaceCache(unreachableDatabase));

        List<Place> places = searchWithBrokenCache.search("empire state building");

        assertEquals(List.of(EMPIRE_STATE), places);
        assertEquals(1, server.requestCount());
    }

    @Test
    void rejectsRequestsThatWouldWaitOverTwoSeconds() throws Exception {
        server.respondWith(200, EMPIRE_STATE_JSON);
        int callerCount = 4;
        CountDownLatch startTogether = new CountDownLatch(1);
        List<Future<String>> outcomes = new ArrayList<>();

        try (ExecutorService callers = Executors.newFixedThreadPool(callerCount)) {
            for (int i = 0; i < callerCount; i++) {
                String query = "place " + i;
                outcomes.add(callers.submit(() -> {
                    startTogether.await();
                    try {
                        placeSearch.search(query);
                        return "ok";
                    } catch (PlaceSearchUnavailableException e) {
                        return e.getMessage();
                    }
                }));
            }
            startTogether.countDown();

            int successes = 0;
            int busyFailures = 0;
            for (Future<String> outcome : outcomes) {
                String result = outcome.get();
                if (result.equals("ok")) {
                    successes++;
                } else if (result.equals("Place search is busy. Try again in a moment.")) {
                    busyFailures++;
                }
            }
            assertTrue(successes >= 1, "Expected at least one request to succeed");
            assertTrue(busyFailures >= 1, "Expected at least one queued request to fail as busy");
            assertEquals(callerCount, successes + busyFailures);
        }

        List<FakeNominatimServer.RecordedRequest> recorded = server.requests();
        for (int i = 1; i < recorded.size(); i++) {
            long gapNanos = recorded.get(i).receivedAtNanos() - recorded.get(i - 1).receivedAtNanos();
            assertTrue(gapNanos >= Duration.ofSeconds(1).toNanos(),
                    "Expected at least 1 second between Nominatim calls, got " + (gapNanos / 1_000_000) + " ms");
        }
    }
}
