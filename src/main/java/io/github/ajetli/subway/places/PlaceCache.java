package io.github.ajetli.subway.places;

import io.github.ajetli.subway.DatabaseConfig;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Caches Nominatim place search results in the place_searches table, one row per normalized query.
 */
public class PlaceCache {

    // Places close and move, so entries older than about six months are looked up again.
    private static final Duration MAX_AGE = Duration.ofDays(183);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String FIND_SEARCH = """
            SELECT places, searched_at
            FROM place_searches
            WHERE query_key = ?""";

    private static final String SAVE_SEARCH = """
            INSERT INTO place_searches (query_key, places, searched_at)
            VALUES (?, ?::jsonb, ?)
            ON CONFLICT (query_key) DO UPDATE SET
                places = EXCLUDED.places,
                searched_at = EXCLUDED.searched_at""";

    private final DatabaseConfig databaseConfig;

    public PlaceCache(DatabaseConfig databaseConfig) {
        this.databaseConfig = databaseConfig;
    }

    public Optional<List<Place>> find(String queryKey, Instant now) throws SQLException {
        try (Connection connection = connect();
             PreparedStatement statement = connection.prepareStatement(FIND_SEARCH)) {
            statement.setString(1, queryKey);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                Instant searchedAt = rows.getObject("searched_at", OffsetDateTime.class).toInstant();
                Instant oldestFresh = now.minus(MAX_AGE);
                if (searchedAt.isBefore(oldestFresh)) {
                    return Optional.empty();
                }
                String placesJson = rows.getString("places");
                return Optional.of(parsePlaces(placesJson));
            }
        }
    }

    public void save(String queryKey, List<Place> places, Instant now) throws SQLException {
        String placesJson = toJson(places);
        try (Connection connection = connect();
             PreparedStatement statement = connection.prepareStatement(SAVE_SEARCH)) {
            statement.setString(1, queryKey);
            statement.setString(2, placesJson);
            statement.setObject(3, now.atOffset(ZoneOffset.UTC));
            statement.executeUpdate();
        }
    }

    private static String toJson(List<Place> places) throws SQLException {
        try {
            return JSON.writeValueAsString(places);
        } catch (JacksonException e) {
            throw new SQLException("Place search results could not be written as JSON", e);
        }
    }

    private static List<Place> parsePlaces(String placesJson) throws SQLException {
        try {
            Place[] parsed = JSON.readValue(placesJson, Place[].class);
            return List.of(parsed);
        } catch (JacksonException e) {
            throw new SQLException("Cached place search JSON could not be read", e);
        }
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(databaseConfig.url(), databaseConfig.user(), databaseConfig.password());
    }
}
