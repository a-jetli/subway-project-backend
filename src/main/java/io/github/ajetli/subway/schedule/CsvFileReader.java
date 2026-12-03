package io.github.ajetli.subway.schedule;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Reads one CSV file one row at a time: a GTFS file (such as stops.txt) inside the schedule zip,
 * or MTA's stations file on disk. It reads row by row because stop_times.txt is over 2 million lines.
 */
class CsvFileReader implements AutoCloseable {

    private final String fileName;
    private final BufferedReader lines;
    private final Map<String, Integer> columnIndexes;
    private int lineNumber;

    CsvFileReader(ZipFile zip, String fileName) throws IOException {
        this(fileName, openZipEntry(zip, fileName));
    }

    CsvFileReader(Path csvFile) throws IOException {
        this(csvFile.getFileName().toString(), Files.newBufferedReader(csvFile, StandardCharsets.UTF_8));
    }

    CsvFileReader(String fileName, BufferedReader lines) throws IOException {
        this.fileName = fileName;
        this.lines = lines;
        try {
            this.columnIndexes = readHeader();
        } catch (IOException | RuntimeException e) {
            try {
                lines.close();
            } catch (IOException closeError) {
                e.addSuppressed(closeError);
            }
            throw e;
        }
    }

    private static BufferedReader openZipEntry(ZipFile zip, String fileName) throws IOException {
        ZipEntry entry = zip.getEntry(fileName);
        if (entry == null) {
            throw new MalformedScheduleException("The schedule zip has no " + fileName);
        }
        return new BufferedReader(new InputStreamReader(zip.getInputStream(entry), StandardCharsets.UTF_8));
    }

    /** Returns the next row, or null at the end of the file, the same way BufferedReader.readLine does. */
    CsvRow readRow() throws IOException {
        String line = readNextNonBlankLine();
        if (line == null) {
            return null;
        }
        List<String> values = splitOrFail(line);
        return new CsvRow(fileName, lineNumber, columnIndexes, values);
    }

    @Override
    public void close() throws IOException {
        lines.close();
    }

    private Map<String, Integer> readHeader() throws IOException {
        String headerLine = readNextNonBlankLine();
        if (headerLine == null) {
            throw new MalformedScheduleException(fileName + " is empty");
        }
        List<String> columnNames = splitOrFail(headerLine);
        Map<String, Integer> indexes = new HashMap<>();
        for (int index = 0; index < columnNames.size(); index++) {
            indexes.put(columnNames.get(index), index);
        }
        return indexes;
    }

    private String readNextNonBlankLine() throws IOException {
        String line = lines.readLine();
        lineNumber++;
        while (line != null && line.isBlank()) {
            line = lines.readLine();
            lineNumber++;
        }
        return line;
    }

    private List<String> splitOrFail(String line) throws MalformedScheduleException {
        try {
            return splitLine(line);
        } catch (IllegalArgumentException e) {
            throw new MalformedScheduleException(fileName + " line " + lineNumber + ": " + e.getMessage());
        }
    }

    /**
     * Splits one CSV line on commas. A value wrapped in double quotes may contain commas,
     * and two double quotes in a row inside it stand for one literal double quote.
     */
    static List<String> splitLine(String line) {
        List<String> values = new ArrayList<>();
        StringBuilder currentValue = new StringBuilder();
        boolean insideQuotes = false;

        for (int index = 0; index < line.length(); index++) {
            char character = line.charAt(index);
            boolean nextIsQuote = index + 1 < line.length() && line.charAt(index + 1) == '"';

            if (insideQuotes && character == '"' && nextIsQuote) {
                currentValue.append('"');
                index++;
            } else if (character == '"') {
                insideQuotes = !insideQuotes;
            } else if (character == ',' && !insideQuotes) {
                values.add(currentValue.toString());
                currentValue.setLength(0);
            } else {
                currentValue.append(character);
            }
        }

        // GTFS allows a quoted value to continue onto the next line. MTA's files never do that, so we fail loudly instead.
        if (insideQuotes) {
            throw new IllegalArgumentException("a quoted value is never closed");
        }
        values.add(currentValue.toString());
        return values;
    }
}
