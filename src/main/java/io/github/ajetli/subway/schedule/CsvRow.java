package io.github.ajetli.subway.schedule;

import java.util.List;
import java.util.Map;

/** One line of a GTFS file. Values are looked up by column name, so column order in the file doesn't matter. */
class CsvRow {

    private final String fileName;
    private final int lineNumber;
    private final Map<String, Integer> columnIndexes;
    private final List<String> values;

    CsvRow(String fileName, int lineNumber, Map<String, Integer> columnIndexes, List<String> values) {
        this.fileName = fileName;
        this.lineNumber = lineNumber;
        this.columnIndexes = columnIndexes;
        this.values = values;
    }

    String get(String columnName) throws MalformedScheduleException {
        Integer index = columnIndexes.get(columnName);
        if (index == null) {
            throw new MalformedScheduleException(fileName + " has no column named " + columnName);
        }
        if (index >= values.size()) {
            throw new MalformedScheduleException(location() + " has too few values");
        }
        return values.get(index);
    }

    /** Empty string when the file doesn't have this column at all (GTFS leaves some columns optional). */
    String getOptional(String columnName) throws MalformedScheduleException {
        Integer index = columnIndexes.get(columnName);
        if (index == null) {
            return "";
        }
        if (index >= values.size()) {
            throw new MalformedScheduleException(location() + " has too few values");
        }
        return values.get(index);
    }

    int getInt(String columnName) throws MalformedScheduleException {
        String value = get(columnName);
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new MalformedScheduleException(location() + ": " + columnName + " is not a whole number: " + value);
        }
    }

    double getDouble(String columnName) throws MalformedScheduleException {
        String value = get(columnName);
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException e) {
            throw new MalformedScheduleException(location() + ": " + columnName + " is not a number: " + value);
        }
    }

    String location() {
        return fileName + " line " + lineNumber;
    }
}
