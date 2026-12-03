package io.github.ajetli.subway;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;

class StartupErrorTest {

    private static final DatabaseConfig CONFIG = new DatabaseConfig("jdbc:postgresql://localhost:5432/subway", "subway", "secret");

    @Test
    void saysHowToStartPostgresOnlyWhenItIsUnreachable() {
        String unreachable = StartupError.explain(CONFIG, "creating the tables in schema.sql",
                new SQLException("Connection refused", "08001"));
        String badPassword = StartupError.explain(CONFIG, "creating the tables in schema.sql",
                new SQLException("password authentication failed", "28P01"));
        String brokenSchema = StartupError.explain(CONFIG, "creating the tables in schema.sql",
                new SQLException("syntax error", "42601"));
        String brokenLoad = StartupError.explain(CONFIG, "loading the schedule",
                new SQLException("relation missing", "42P01"));

        assertTrue(unreachable.contains("docker compose up -d"));
        assertTrue(badPassword.contains("refused the login"));
        assertTrue(brokenSchema.contains("schema.sql"));
        assertTrue(brokenLoad.contains("loading the schedule"));
        assertFalse(badPassword.contains("docker compose up -d"));
        assertFalse(brokenSchema.contains("docker compose up -d"));
        assertFalse(brokenLoad.contains("schema.sql"));
    }

    @Test
    void neverPrintsAPasswordHiddenInTheUrl() {
        DatabaseConfig config = new DatabaseConfig("jdbc:postgresql://localhost/subway?password=secret", "subway", "x");

        assertFalse(StartupError.explain(config, "loading the schedule",
                new SQLException("Connection refused", "08001")).contains("secret"));
        assertFalse(config.toString().contains("secret"));
    }
}
