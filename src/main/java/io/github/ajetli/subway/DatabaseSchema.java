package io.github.ajetli.subway;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/** Creates every table in schema.sql that doesn't exist yet. Safe to run at every startup. */
public class DatabaseSchema {

    private DatabaseSchema() {
    }

    public static void createTablesIfMissing(DatabaseConfig databaseConfig) throws SQLException, IOException {
        String schema = readSchemaFile();
        try (Connection connection = DriverManager.getConnection(
                     databaseConfig.url(), databaseConfig.user(), databaseConfig.password());
             Statement statement = connection.createStatement()) {
            statement.execute(schema);
        }
    }

    private static String readSchemaFile() throws IOException {
        try (InputStream schemaFile = DatabaseSchema.class.getResourceAsStream("/schema.sql")) {
            if (schemaFile == null) {
                throw new IOException("schema.sql is missing from the resources folder");
            }
            return new String(schemaFile.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
