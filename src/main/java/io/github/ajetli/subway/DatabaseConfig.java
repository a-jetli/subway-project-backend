package io.github.ajetli.subway;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;

public record DatabaseConfig(String url, String user, String password) {

    // These match docker-compose.yml, so a local run needs no setup. A deployed server sets all three.
    private static final String LOCAL_URL = "jdbc:postgresql://localhost:5432/subway";
    private static final String LOCAL_USER = "subway";
    private static final String LOCAL_PASSWORD = "subway_local";

    public Connection openConnection() throws SQLException {
        return DriverManager.getConnection(url, user, password);
    }

    public static DatabaseConfig fromEnvironment(Map<String, String> environment) {
        String url = environment.getOrDefault("SUBWAY_DB_URL", LOCAL_URL);
        String user = environment.getOrDefault("SUBWAY_DB_USER", LOCAL_USER);
        String password = environment.getOrDefault("SUBWAY_DB_PASSWORD", LOCAL_PASSWORD);
        return new DatabaseConfig(url, user, password);
    }

    /** The url up to "?". A JDBC url can carry a password after it, so only this form belongs in a message. */
    public String urlWithoutParameters() {
        return url.split("\\?")[0];
    }

    // A record's built-in toString prints every field, which would put the password in any log line.
    @Override
    public String toString() {
        return "DatabaseConfig[url=" + urlWithoutParameters() + ", user=" + user + ", password=hidden]";
    }
}
