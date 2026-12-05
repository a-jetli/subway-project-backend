package io.github.ajetli.subway.schedule;

import java.io.IOException;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipFile;

/**
 * Reads a GTFS schedule zip, plus MTA's stations file, into a Schedule.
 * Throws if any file is missing or a row breaks the rules.
 */
public class ScheduleParser {

    private ScheduleParser() {
    }

    /** Parses a schedule with no station groups. Use the three-argument overload to apply station groups. */
    public static Schedule parse(Path zipPath, Path stationsFile) throws IOException {
        return parse(zipPath, stationsFile, StationGroups.empty());
    }

    public static Schedule parse(Path zipPath, Path stationsFile, StationGroups stationGroups) throws IOException {
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            Map<String, Stop> stopsById = readStops(zip);
            Map<String, Route> routesById = readRoutes(zip);
            Map<String, Trip> tripsById = readTrips(zip, routesById);
            Map<String, List<StopTime>> stopTimesByTripId = readStopTimes(zip, tripsById, stopsById);
            Map<String, ServiceCalendar> calendarsByServiceId = readCalendars(zip);
            List<ServiceChange> serviceChanges = readServiceChanges(zip);
            List<Transfer> transfers = readTransfers(zip, stopsById);
            Map<String, StationDetails> detailsByStationId = readStationDetails(stationsFile, stopsById);
            Map<String, List<ShapePoint>> shapePointsByShapeId = readShapes(zip);

            if (tripsById.isEmpty() || stopTimesByTripId.isEmpty()) {
                throw new MalformedScheduleException("The schedule has no trips");
            }
            return new Schedule(stopsById, routesById, tripsById, stopTimesByTripId,
                    calendarsByServiceId, serviceChanges, transfers, detailsByStationId, shapePointsByShapeId,
                    stationGroups);
        }
    }

    private static Map<String, Stop> readStops(ZipFile zip) throws IOException {
        Map<String, Stop> stopsById = new HashMap<>();
        try (CsvFileReader reader = new CsvFileReader(zip, "stops.txt")) {
            CsvRow row = reader.readRow();
            while (row != null) {
                String parentStationId = row.get("parent_station");
                if (parentStationId.isEmpty()) {
                    parentStationId = null;
                }
                Stop stop = new Stop(
                        row.get("stop_id"),
                        row.get("stop_name"),
                        row.getDouble("stop_lat"),
                        row.getDouble("stop_lon"),
                        parentStationId);
                stopsById.put(stop.stopId(), stop);
                row = reader.readRow();
            }
        }
        return stopsById;
    }

    private static Map<String, Route> readRoutes(ZipFile zip) throws IOException {
        Map<String, Route> routesById = new HashMap<>();
        try (CsvFileReader reader = new CsvFileReader(zip, "routes.txt")) {
            CsvRow row = reader.readRow();
            while (row != null) {
                Route route = new Route(
                        row.get("route_id"),
                        row.get("route_short_name"),
                        row.get("route_long_name"),
                        row.get("route_color"),
                        row.get("route_text_color"));
                routesById.put(route.routeId(), route);
                row = reader.readRow();
            }
        }
        return routesById;
    }

    private static Map<String, Trip> readTrips(ZipFile zip, Map<String, Route> routesById) throws IOException {
        Map<String, Trip> tripsById = new HashMap<>();
        try (CsvFileReader reader = new CsvFileReader(zip, "trips.txt")) {
            CsvRow row = reader.readRow();
            while (row != null) {
                String routeId = row.get("route_id");
                if (!routesById.containsKey(routeId)) {
                    throw new MalformedScheduleException(row.location() + ": unknown route_id " + routeId);
                }
                String shapeId = row.getOptional("shape_id");
                if (shapeId.isEmpty()) {
                    shapeId = null;
                }
                Trip trip = new Trip(
                        row.get("trip_id"),
                        routeId,
                        row.get("service_id"),
                        row.get("trip_headsign"),
                        Direction.fromGtfsDirectionId(row.get("direction_id")),
                        shapeId);
                tripsById.put(trip.tripId(), trip);
                row = reader.readRow();
            }
        }
        return tripsById;
    }

    private static Map<String, List<StopTime>> readStopTimes(
            ZipFile zip, Map<String, Trip> tripsById, Map<String, Stop> stopsById) throws IOException {
        Map<String, List<StopTime>> stopTimesByTripId = new HashMap<>();
        try (CsvFileReader reader = new CsvFileReader(zip, "stop_times.txt")) {
            CsvRow row = reader.readRow();
            while (row != null) {
                Trip trip = tripsById.get(row.get("trip_id"));
                Stop stop = stopsById.get(row.get("stop_id"));
                if (trip == null || stop == null) {
                    throw new MalformedScheduleException(row.location() + ": unknown trip_id or stop_id");
                }
                // Reusing the Trip's and Stop's own ID strings instead of the ones just read saves two copies
                // per row, which adds up over 2 million rows.
                StopTime stopTime = new StopTime(
                        trip.tripId(),
                        stop.stopId(),
                        row.getInt("stop_sequence"),
                        parseSecondsAfterMidnight(row, "arrival_time"),
                        parseSecondsAfterMidnight(row, "departure_time"));
                List<StopTime> tripStopTimes = stopTimesByTripId.get(trip.tripId());
                if (tripStopTimes == null) {
                    tripStopTimes = new ArrayList<>();
                    stopTimesByTripId.put(trip.tripId(), tripStopTimes);
                }
                tripStopTimes.add(stopTime);
                row = reader.readRow();
            }
        }
        return stopTimesByTripId;
    }

    private static Map<String, ServiceCalendar> readCalendars(ZipFile zip) throws IOException {
        Map<String, ServiceCalendar> calendarsByServiceId = new HashMap<>();
        try (CsvFileReader reader = new CsvFileReader(zip, "calendar.txt")) {
            CsvRow row = reader.readRow();
            while (row != null) {
                ServiceCalendar calendar = new ServiceCalendar(
                        row.get("service_id"),
                        readDaysOfWeek(row),
                        parseDate(row, "start_date"),
                        parseDate(row, "end_date"));
                calendarsByServiceId.put(calendar.serviceId(), calendar);
                row = reader.readRow();
            }
        }
        return calendarsByServiceId;
    }

    // calendar.txt has one 0-or-1 column per weekday, named "monday" through "sunday".
    private static Set<DayOfWeek> readDaysOfWeek(CsvRow row) throws MalformedScheduleException {
        Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
        for (DayOfWeek day : DayOfWeek.values()) {
            String columnName = day.name().toLowerCase();
            if (row.get(columnName).equals("1")) {
                days.add(day);
            }
        }
        return days;
    }

    private static List<ServiceChange> readServiceChanges(ZipFile zip) throws IOException {
        List<ServiceChange> serviceChanges = new ArrayList<>();
        try (CsvFileReader reader = new CsvFileReader(zip, "calendar_dates.txt")) {
            CsvRow row = reader.readRow();
            while (row != null) {
                ServiceChange change = new ServiceChange(
                        row.get("service_id"),
                        parseDate(row, "date"),
                        ServiceChangeType.fromGtfsExceptionType(row.get("exception_type")));
                serviceChanges.add(change);
                row = reader.readRow();
            }
        }
        return serviceChanges;
    }

    private static List<Transfer> readTransfers(ZipFile zip, Map<String, Stop> stopsById) throws IOException {
        List<Transfer> transfers = new ArrayList<>();
        try (CsvFileReader reader = new CsvFileReader(zip, "transfers.txt")) {
            CsvRow row = reader.readRow();
            while (row != null) {
                String fromStopId = row.get("from_stop_id");
                String toStopId = row.get("to_stop_id");
                if (!stopsById.containsKey(fromStopId) || !stopsById.containsKey(toStopId)) {
                    throw new MalformedScheduleException(row.location() + ": unknown stop in transfer");
                }
                int minTransferTime = row.getInt("min_transfer_time");
                if (minTransferTime < 0) {
                    throw new MalformedScheduleException(
                            row.location() + ": min_transfer_time is negative: " + minTransferTime);
                }
                transfers.add(new Transfer(fromStopId, toStopId, minTransferTime));
                row = reader.readRow();
            }
        }
        return transfers;
    }

    /**
     * Reads MTA's stations file (the "MTA Subway Stations" dataset on data.ny.gov). It comes from a
     * different MTA team than the schedule, so a row for a station the schedule doesn't have is skipped
     * instead of failing the whole schedule.
     */
    private static Map<String, StationDetails> readStationDetails(Path stationsFile, Map<String, Stop> stopsById)
            throws IOException {
        Map<String, StationDetails> detailsByStationId = new HashMap<>();
        try (CsvFileReader reader = new CsvFileReader(stationsFile)) {
            CsvRow row = reader.readRow();
            while (row != null) {
                String stationId = row.get("GTFS Stop ID");
                Stop station = stopsById.get(stationId);
                if (station != null && station.isStation()) {
                    StationDetails details = new StationDetails(
                            station.stopId(),
                            row.get("Complex ID"),
                            row.get("North Direction Label"),
                            row.get("South Direction Label"));
                    detailsByStationId.put(details.stationId(), details);
                }
                row = reader.readRow();
            }
        }
        return detailsByStationId;
    }

    private static Map<String, List<ShapePoint>> readShapes(ZipFile zip) throws IOException {
        Map<String, List<ShapePoint>> shapePointsByShapeId = new HashMap<>();
        try (CsvFileReader reader = new CsvFileReader(zip, "shapes.txt")) {
            CsvRow row = reader.readRow();
            while (row != null) {
                String shapeId = row.get("shape_id");
                ShapePoint point = new ShapePoint(
                        row.getInt("shape_pt_sequence"),
                        row.getDouble("shape_pt_lat"),
                        row.getDouble("shape_pt_lon"));
                List<ShapePoint> points = shapePointsByShapeId.get(shapeId);
                if (points == null) {
                    points = new ArrayList<>();
                    shapePointsByShapeId.put(shapeId, points);
                }
                points.add(point);
                row = reader.readRow();
            }
        }
        return shapePointsByShapeId;
    }

    /** Turns a GTFS time like "25:30:00" into seconds: 25 * 3600 + 30 * 60 + 0. */
    private static int parseSecondsAfterMidnight(CsvRow row, String columnName) throws MalformedScheduleException {
        String time = row.get(columnName);
        String[] parts = time.split(":", -1);
        if (parts.length != 3) {
            throw new MalformedScheduleException(row.location() + ": " + columnName + " is not HH:MM:SS: " + time);
        }
        try {
            int hours = Integer.parseInt(parts[0]);
            int minutes = Integer.parseInt(parts[1]);
            int seconds = Integer.parseInt(parts[2]);
            if (hours < 0 || minutes < 0 || minutes > 59 || seconds < 0 || seconds > 59) {
                throw new MalformedScheduleException(row.location() + ": " + columnName + " is not a valid time: " + time);
            }
            return hours * 3600 + minutes * 60 + seconds;
        } catch (NumberFormatException e) {
            throw new MalformedScheduleException(row.location() + ": " + columnName + " is not HH:MM:SS: " + time);
        }
    }

    /** GTFS dates look like "20261123". */
    private static LocalDate parseDate(CsvRow row, String columnName) throws MalformedScheduleException {
        String date = row.get(columnName);
        try {
            return LocalDate.parse(date, DateTimeFormatter.BASIC_ISO_DATE);
        } catch (DateTimeParseException e) {
            throw new MalformedScheduleException(row.location() + ": " + columnName + " is not a YYYYMMDD date: " + date);
        }
    }
}
