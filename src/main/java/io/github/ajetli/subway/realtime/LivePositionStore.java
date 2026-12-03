package io.github.ajetli.subway.realtime;

import io.github.ajetli.subway.DatabaseConfig;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * Keeps where each live train was last seen in the live_train_positions table, one row per train.
 * Because the rows live in Postgres, the last known positions survive a backend restart.
 */
public class LivePositionStore {

    // Inserts a new train, or updates a known one. The WHERE keeps an older report from
    // overwriting a newer one if feeds ever arrive out of order.
    private static final String SAVE_POSITION = """
            INSERT INTO live_train_positions
                (trip_id, start_date, route_id, stop_id, status, position_time, seen_in_feed_at, assigned)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (trip_id, start_date) DO UPDATE SET
                route_id = EXCLUDED.route_id,
                stop_id = EXCLUDED.stop_id,
                status = EXCLUDED.status,
                position_time = EXCLUDED.position_time,
                seen_in_feed_at = EXCLUDED.seen_in_feed_at,
                assigned = EXCLUDED.assigned
            WHERE live_train_positions.seen_in_feed_at <= EXCLUDED.seen_in_feed_at""";

    private final DatabaseConfig databaseConfig;

    public LivePositionStore(DatabaseConfig databaseConfig) {
        this.databaseConfig = databaseConfig;
    }

    /** Saves all new positions from a refresh in one transaction: all of them land, or none do. */
    public void save(List<LivePosition> positions) throws SQLException {
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(SAVE_POSITION)) {
                for (LivePosition position : positions) {
                    addToBatch(statement, position);
                }
                statement.executeBatch();
                connection.commit();
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            }
        }
    }

    private static void addToBatch(PreparedStatement statement, LivePosition position) throws SQLException {
        statement.setString(1, position.tripId());
        statement.setObject(2, position.startDate());
        statement.setString(3, position.routeId());
        statement.setString(4, position.stopId());
        statement.setString(5, position.status().name());
        statement.setObject(6, position.positionTime().atOffset(ZoneOffset.UTC));
        statement.setObject(7, position.seenInFeedAt().atOffset(ZoneOffset.UTC));
        statement.setBoolean(8, position.assigned());
        statement.addBatch();
    }

    /** Deletes trains no feed has listed since the cutoff, such as runs that finished. Returns how many. */
    public int deleteNotSeenSince(Instant cutoff) throws SQLException {
        String sql = "DELETE FROM live_train_positions WHERE seen_in_feed_at < ?";
        try (Connection connection = connect();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, cutoff.atOffset(ZoneOffset.UTC));
            return statement.executeUpdate();
        }
    }

    public List<LivePosition> loadAll() throws SQLException {
        List<LivePosition> positions = new ArrayList<>();
        String sql = """
                SELECT trip_id, start_date, route_id, stop_id, status, position_time, seen_in_feed_at, assigned
                FROM live_train_positions""";
        try (Connection connection = connect();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                positions.add(toLivePosition(rows));
            }
        }
        return positions;
    }

    private static LivePosition toLivePosition(ResultSet row) throws SQLException {
        return new LivePosition(
                row.getString("trip_id"),
                row.getString("route_id"),
                row.getObject("start_date", LocalDate.class),
                row.getString("stop_id"),
                TrainStatus.valueOf(row.getString("status")),
                row.getObject("position_time", OffsetDateTime.class).toInstant(),
                row.getObject("seen_in_feed_at", OffsetDateTime.class).toInstant(),
                row.getBoolean("assigned"));
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(databaseConfig.url(), databaseConfig.user(), databaseConfig.password());
    }
}
