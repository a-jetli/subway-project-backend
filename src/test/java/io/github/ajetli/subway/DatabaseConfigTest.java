package io.github.ajetli.subway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Map;
import org.junit.jupiter.api.Test;

class DatabaseConfigTest {

    @Test
    void usesLocalDockerDatabaseWhenNothingIsSet() {
        Map<String, String> emptyEnvironment = Map.of();

        DatabaseConfig config = DatabaseConfig.fromEnvironment(emptyEnvironment);

        assertEquals("jdbc:postgresql://localhost:5432/subway", config.url());
        assertEquals("subway", config.user());
    }

    @Test
    void environmentValuesReplaceTheLocalDefaults() {
        Map<String, String> serverEnvironment = Map.of(
                "SUBWAY_DB_URL", "jdbc:postgresql://db.example.com:5432/subway",
                "SUBWAY_DB_USER", "server_user",
                "SUBWAY_DB_PASSWORD", "server_password");

        DatabaseConfig config = DatabaseConfig.fromEnvironment(serverEnvironment);

        assertEquals("jdbc:postgresql://db.example.com:5432/subway", config.url());
        assertEquals("server_user", config.user());
        assertEquals("server_password", config.password());
    }

    @Test
    void printingTheConfigDoesNotShowThePassword() {
        Map<String, String> serverEnvironment = Map.of("SUBWAY_DB_PASSWORD", "server_password");

        DatabaseConfig config = DatabaseConfig.fromEnvironment(serverEnvironment);

        assertFalse(config.toString().contains("server_password"));
    }
}
