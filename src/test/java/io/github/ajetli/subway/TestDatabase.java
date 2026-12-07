package io.github.ajetli.subway;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

/**
 * A throwaway Postgres schema (a named section of the database with its own tables) for one test,
 * with every table from schema.sql already created,
 * so tests never touch the app's real tables. Needs the local Postgres from docker-compose.yml;
 * without it, tests that use this are skipped, not failed. CI sets SUBWAY_REQUIRE_DB=true so a missing
 * Postgres fails the run instead of passing it with every database test skipped.
 */
public class TestDatabase implements AutoCloseable {

    private final DatabaseConfig localConfig;
    private final String schemaName;
    private final DatabaseConfig config;

    private TestDatabase(DatabaseConfig localConfig, String schemaName) {
        this.localConfig = localConfig;
        this.schemaName = schemaName;
        String separator = "?";
        if (localConfig.url().contains("?")) {
            separator = "&";
        }
        String url = localConfig.url() + separator + "currentSchema=" + schemaName;
        this.config = new DatabaseConfig(url, localConfig.user(), localConfig.password());
    }

    public static TestDatabase create() throws SQLException, IOException {
        DatabaseConfig localConfig = DatabaseConfig.fromEnvironment(System.getenv());
        boolean reachable = isReachable(localConfig);
        boolean required = "true".equals(System.getenv("SUBWAY_REQUIRE_DB"));
        if (required && !reachable) {
            throw new IllegalStateException("SUBWAY_REQUIRE_DB is true but Postgres can't be reached at " + localConfig.url());
        }
        assumeTrue(reachable, "Postgres isn't running. Start it with: docker compose up -d");
        String schemaName = "test_" + UUID.randomUUID().toString().replace("-", "");
        TestDatabase database = new TestDatabase(localConfig, schemaName);
        database.execute(localConfig, "CREATE SCHEMA " + schemaName);
        DatabaseSchema.createTablesIfMissing(database.config());
        return database;
    }

    public DatabaseConfig config() {
        return config;
    }

    public long countRows(String table) throws SQLException {
        try (Connection connection = connect(config);
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT count(*) FROM " + table)) {
            rows.next();
            return rows.getLong(1);
        }
    }

    public void execute(String sql) throws SQLException {
        execute(config, sql);
    }

    @Override
    public void close() throws SQLException {
        execute(localConfig, "DROP SCHEMA " + schemaName + " CASCADE");
    }

    private static boolean isReachable(DatabaseConfig databaseConfig) {
        try (Connection connection = connect(databaseConfig)) {
            return true;
        } catch (SQLException e) {
            return false;
        }
    }

    private void execute(DatabaseConfig databaseConfig, String sql) throws SQLException {
        try (Connection connection = connect(databaseConfig);
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static Connection connect(DatabaseConfig databaseConfig) throws SQLException {
        return DriverManager.getConnection(databaseConfig.url(), databaseConfig.user(), databaseConfig.password());
    }
}
