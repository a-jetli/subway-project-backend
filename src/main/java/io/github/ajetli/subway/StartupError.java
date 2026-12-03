package io.github.ajetli.subway;

import java.sql.SQLException;

/** Turns a database failure at startup into a message that says what to do about it. */
class StartupError {

    private StartupError() {
    }

    /** Every SQLException carries a five-character code. The first two characters say what kind of problem it is. */
    static String explain(DatabaseConfig databaseConfig, String step, SQLException error) {
        String code = "";
        if (error.getSQLState() != null) {
            code = error.getSQLState();
        }
        if (code.startsWith("08")) {
            return "Can't reach Postgres at " + databaseConfig.urlWithoutParameters()
                    + ". Start it with: docker compose up -d";
        }
        if (code.startsWith("28")) {
            return "Postgres refused the login for user " + databaseConfig.user()
                    + ". Check SUBWAY_DB_USER and SUBWAY_DB_PASSWORD.";
        }
        return "Postgres is running, but " + step + " failed: " + error.getMessage();
    }
}
