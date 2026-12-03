package io.github.ajetli.subway.schedule;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import org.postgresql.PGConnection;
import org.postgresql.copy.PGCopyOutputStream;

/**
 * Streams rows into one table with Postgres's COPY command, which loads millions of rows far faster
 * than one INSERT per row. Rows are written as CSV: fields separated by commas, one row per line.
 * Closing the writer finishes the COPY.
 */
class CopyRowWriter implements AutoCloseable {

    private final Writer writer;
    private boolean atStartOfRow = true;

    CopyRowWriter(Connection connection, String tableAndColumns) throws SQLException {
        PGConnection postgresConnection = connection.unwrap(PGConnection.class);
        String copyCommand = "COPY " + tableAndColumns + " FROM STDIN (FORMAT csv)";
        PGCopyOutputStream copyStream = new PGCopyOutputStream(postgresConnection, copyCommand);
        this.writer = new BufferedWriter(new OutputStreamWriter(copyStream, StandardCharsets.UTF_8));
    }

    /** Text goes in double quotes, with any quote inside doubled, so commas in names are safe. Null becomes NULL. */
    void text(String value) throws IOException {
        startField();
        if (value == null) {
            return;
        }
        writer.write('"');
        writer.write(value.replace("\"", "\"\""));
        writer.write('"');
    }

    void number(long value) throws IOException {
        startField();
        writer.write(Long.toString(value));
    }

    void number(double value) throws IOException {
        startField();
        writer.write(Double.toString(value));
    }

    void bool(boolean value) throws IOException {
        startField();
        writer.write(Boolean.toString(value));
    }

    /** Writes the date as 2026-11-23, which Postgres reads as a DATE. */
    void date(LocalDate value) throws IOException {
        startField();
        writer.write(value.toString());
    }

    void endRow() throws IOException {
        writer.write('\n');
        atStartOfRow = true;
    }

    private void startField() throws IOException {
        if (!atStartOfRow) {
            writer.write(',');
        }
        atStartOfRow = false;
    }

    @Override
    public void close() throws IOException {
        writer.close();
    }
}
