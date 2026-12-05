package io.github.ajetli.subway.places;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.ajetli.subway.TestDatabase;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PlaceCacheTest {

    private static final Instant NOON = Instant.parse("2026-12-04T17:00:00Z");

    private TestDatabase database;
    private PlaceCache cache;

    @BeforeEach
    void createDatabase() throws Exception {
        database = TestDatabase.create();
        cache = new PlaceCache(database.config());
    }

    @AfterEach
    void dropDatabase() throws Exception {
        // Without Postgres, TestDatabase.create() skips the test before setup finishes, so this can still be null.
        if (database != null) {
            database.close();
        }
    }

    @Test
    void returnsEmptyWhenQueryIsNotCached() throws Exception {
        assertEquals(Optional.empty(), cache.find("empire state building", NOON));
    }

    @Test
    void savesAndFindsTheSamePlaces() throws Exception {
        List<Place> places = List.of(
                new Place("Empire State Building", "Empire State Building, 350 5th Ave, New York", 40.74844, -73.98566),
                new Place("Bryant Park", "Bryant Park, Manhattan, New York", 40.7536, -73.9832));

        cache.save("empire state building", places, NOON);

        assertEquals(Optional.of(places), cache.find("empire state building", NOON.plus(Duration.ofDays(10))));
    }

    @Test
    void anEmptyResultRoundTripsAsACacheHit() throws Exception {
        cache.save("not a real place", List.of(), NOON);

        assertEquals(Optional.of(List.of()), cache.find("not a real place", NOON.plusSeconds(60)));
    }

    @Test
    void treatsEntriesOlderThan183DaysAsMissing() throws Exception {
        List<Place> places = List.of(new Place("Central Park", "Central Park, Manhattan, New York", 40.78255, -73.96558));
        cache.save("central park", places, NOON);

        Instant atLimit = NOON.plus(Duration.ofDays(183));
        Instant pastLimit = atLimit.plusSeconds(1);

        assertEquals(Optional.of(places), cache.find("central park", atLimit));
        assertEquals(Optional.empty(), cache.find("central park", pastLimit));
    }

    @Test
    void savingTwiceReplacesTheExistingRow() throws Exception {
        List<Place> older = List.of(new Place("Old Name", "Old Address", 40.70, -74.00));
        List<Place> newer = List.of(new Place("New Name", "New Address", 40.75, -73.99));

        cache.save("empire state building", older, NOON);
        cache.save("empire state building", newer, NOON.plus(Duration.ofDays(1)));

        assertEquals(1, database.countRows("place_searches"));
        assertEquals(Optional.of(newer), cache.find("empire state building", NOON.plus(Duration.ofDays(2))));
    }
}
