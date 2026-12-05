package io.github.ajetli.subway.schedule;

import io.github.ajetli.subway.DatabaseConfig;
import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Saves schedule versions to Postgres and loads them back. DatabaseSchema creates the tables from schema.sql.
 * Each save is one transaction: it lands completely or not at all, so the newest version in the
 * database is always a complete one.
 */
public class ScheduleStore {

    // Rows fetched from Postgres per round trip while loading. Without it the driver would pull
    // all 2 million stop times into memory before handing over the first one.
    private static final int FETCH_SIZE = 10_000;

    private final DatabaseConfig databaseConfig;
    private final StationGroups stationGroups;

    public ScheduleStore(DatabaseConfig databaseConfig) {
        this(databaseConfig, StationGroups.loadDefault());
    }

    public ScheduleStore(DatabaseConfig databaseConfig, StationGroups stationGroups) {
        this.databaseConfig = databaseConfig;
        this.stationGroups = stationGroups;
    }

    StationGroups stationGroups() {
        return stationGroups;
    }

    /** Saves the schedule as a new version and returns its versionId. contentHash is the downloaded files' hash. */
    public long saveNewVersion(Schedule schedule, String sourceFile, String contentHash) throws SQLException, IOException {
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            try {
                long versionId = insertVersion(connection, sourceFile, contentHash);
                copyStops(connection, versionId, schedule);
                copyRoutes(connection, versionId, schedule);
                copyTrips(connection, versionId, schedule);
                copyStopTimes(connection, versionId, schedule);
                copyCalendars(connection, versionId, schedule);
                copyServiceChanges(connection, versionId, schedule);
                copyTransfers(connection, versionId, schedule);
                copyStationDetails(connection, versionId, schedule);
                copyShapes(connection, versionId, schedule);
                connection.commit();
                return versionId;
            } catch (SQLException | IOException e) {
                connection.rollback();
                throw e;
            }
        }
    }

    /** The newest saved version, or empty if the database has none yet. */
    public Optional<Schedule> loadNewestVersion() throws SQLException {
        try (Connection connection = connect()) {
            Optional<Long> newestVersionId = findNewestVersionId(connection);
            if (newestVersionId.isEmpty()) {
                return Optional.empty();
            }
            // Turning off auto-commit is what lets the driver fetch rows in batches (FETCH_SIZE).
            connection.setAutoCommit(false);
            Schedule schedule = loadVersion(connection, newestVersionId.get(), stationGroups);
            connection.commit();
            return Optional.of(schedule);
        }
    }

    /** Deletes older versions. ON DELETE CASCADE removes their rows from every table. */
    public void deleteAllButNewest(int versionsToKeep) throws SQLException {
        String sql = """
                DELETE FROM schedule_versions
                WHERE version_id NOT IN (
                    SELECT version_id FROM schedule_versions ORDER BY version_id DESC LIMIT ?
                )""";
        try (Connection connection = connect();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, versionsToKeep);
            statement.executeUpdate();
        }
    }

    /** The content hash of the newest version. Empty if there is no version, or it was saved before hashes existed. */
    public Optional<String> findNewestContentHash() throws SQLException {
        String sql = "SELECT content_hash FROM schedule_versions ORDER BY version_id DESC LIMIT 1";
        try (Connection connection = connect();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            if (!rows.next()) {
                return Optional.empty();
            }
            return Optional.ofNullable(rows.getString("content_hash"));
        }
    }

    /** Whether the newest saved version has any rows in shapes. False if there is no version yet. */
    public boolean newestVersionHasShapes() throws SQLException {
        String sql = """
                SELECT EXISTS (
                    SELECT 1 FROM shapes
                    WHERE version_id = (SELECT max(version_id) FROM schedule_versions)
                )""";
        try (Connection connection = connect();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getBoolean(1);
        }
    }

    public List<Long> listVersionIdsNewestFirst() throws SQLException {
        List<Long> versionIds = new ArrayList<>();
        try (Connection connection = connect();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT version_id FROM schedule_versions ORDER BY version_id DESC")) {
            while (rows.next()) {
                versionIds.add(rows.getLong("version_id"));
            }
        }
        return versionIds;
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(databaseConfig.url(), databaseConfig.user(), databaseConfig.password());
    }

    private static Optional<Long> findNewestVersionId(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT max(version_id) AS newest FROM schedule_versions")) {
            rows.next();
            long newest = rows.getLong("newest");
            if (rows.wasNull()) {
                return Optional.empty();
            }
            return Optional.of(newest);
        }
    }

    private static long insertVersion(Connection connection, String sourceFile, String contentHash) throws SQLException {
        String sql = "INSERT INTO schedule_versions (source_file, content_hash) VALUES (?, ?) RETURNING version_id";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, sourceFile);
            statement.setString(2, contentHash);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong("version_id");
            }
        }
    }

    private static void copyStops(Connection connection, long versionId, Schedule schedule) throws SQLException, IOException {
        String table = "stops (version_id, stop_id, name, latitude, longitude, parent_station_id)";
        try (CopyRowWriter rows = new CopyRowWriter(connection, table)) {
            for (Stop stop : schedule.stops()) {
                rows.number(versionId);
                rows.text(stop.stopId());
                rows.text(stop.name());
                rows.number(stop.latitude());
                rows.number(stop.longitude());
                rows.text(stop.parentStationId());
                rows.endRow();
            }
        }
    }

    private static void copyRoutes(Connection connection, long versionId, Schedule schedule) throws SQLException, IOException {
        String table = "routes (version_id, route_id, short_name, long_name, color, text_color)";
        try (CopyRowWriter rows = new CopyRowWriter(connection, table)) {
            for (Route route : schedule.routes()) {
                rows.number(versionId);
                rows.text(route.routeId());
                rows.text(route.shortName());
                rows.text(route.longName());
                rows.text(route.color());
                rows.text(route.textColor());
                rows.endRow();
            }
        }
    }

    private static void copyTrips(Connection connection, long versionId, Schedule schedule) throws SQLException, IOException {
        String table = "trips (version_id, trip_id, route_id, service_id, headsign, direction, shape_id)";
        try (CopyRowWriter rows = new CopyRowWriter(connection, table)) {
            for (Trip trip : schedule.trips()) {
                rows.number(versionId);
                rows.text(trip.tripId());
                rows.text(trip.routeId());
                rows.text(trip.serviceId());
                rows.text(trip.headsign());
                rows.text(trip.direction().name());
                rows.text(trip.shapeId());
                rows.endRow();
            }
        }
    }

    private static void copyStopTimes(Connection connection, long versionId, Schedule schedule) throws SQLException, IOException {
        String table = "stop_times (version_id, trip_id, stop_sequence, stop_id, arrival_seconds, departure_seconds)";
        try (CopyRowWriter rows = new CopyRowWriter(connection, table)) {
            for (Trip trip : schedule.trips()) {
                for (StopTime stopTime : schedule.stopTimesForTrip(trip.tripId())) {
                    rows.number(versionId);
                    rows.text(stopTime.tripId());
                    rows.number(stopTime.stopSequence());
                    rows.text(stopTime.stopId());
                    rows.number(stopTime.arrivalSecondsAfterMidnight());
                    rows.number(stopTime.departureSecondsAfterMidnight());
                    rows.endRow();
                }
            }
        }
    }

    private static void copyCalendars(Connection connection, long versionId, Schedule schedule) throws SQLException, IOException {
        String table = "service_calendars (version_id, service_id, "
                + "monday, tuesday, wednesday, thursday, friday, saturday, sunday, start_date, end_date)";
        try (CopyRowWriter rows = new CopyRowWriter(connection, table)) {
            for (ServiceCalendar calendar : schedule.calendars()) {
                rows.number(versionId);
                rows.text(calendar.serviceId());
                // DayOfWeek.values() runs MONDAY to SUNDAY, the same order as the columns.
                for (DayOfWeek day : DayOfWeek.values()) {
                    rows.bool(calendar.daysOfWeek().contains(day));
                }
                rows.date(calendar.startDate());
                rows.date(calendar.endDate());
                rows.endRow();
            }
        }
    }

    private static void copyServiceChanges(Connection connection, long versionId, Schedule schedule) throws SQLException, IOException {
        String table = "service_changes (version_id, service_id, change_date, change_type)";
        try (CopyRowWriter rows = new CopyRowWriter(connection, table)) {
            for (ServiceChange change : schedule.serviceChanges()) {
                rows.number(versionId);
                rows.text(change.serviceId());
                rows.date(change.date());
                rows.text(change.type().name());
                rows.endRow();
            }
        }
    }

    private static void copyTransfers(Connection connection, long versionId, Schedule schedule) throws SQLException, IOException {
        String table = "transfers (version_id, from_stop_id, to_stop_id, min_transfer_seconds)";
        try (CopyRowWriter rows = new CopyRowWriter(connection, table)) {
            for (Transfer transfer : schedule.transfers()) {
                rows.number(versionId);
                rows.text(transfer.fromStopId());
                rows.text(transfer.toStopId());
                rows.number(transfer.minTransferSeconds());
                rows.endRow();
            }
        }
    }

    private static void copyStationDetails(Connection connection, long versionId, Schedule schedule)
            throws SQLException, IOException {
        String table = "station_details (version_id, station_id, complex_id, north_label, south_label)";
        try (CopyRowWriter rows = new CopyRowWriter(connection, table)) {
            for (Stop stop : schedule.stops()) {
                Optional<StationDetails> details = schedule.findStationDetails(stop.stopId());
                if (details.isEmpty()) {
                    continue;
                }
                rows.number(versionId);
                rows.text(details.get().stationId());
                rows.text(details.get().complexId());
                rows.text(details.get().northLabel());
                rows.text(details.get().southLabel());
                rows.endRow();
            }
        }
    }

    private static void copyShapes(Connection connection, long versionId, Schedule schedule)
            throws SQLException, IOException {
        String table = "shapes (version_id, shape_id, sequence, latitude, longitude)";
        try (CopyRowWriter rows = new CopyRowWriter(connection, table)) {
            for (String shapeId : schedule.shapeIds()) {
                for (ShapePoint point : schedule.shapePoints(shapeId)) {
                    rows.number(versionId);
                    rows.text(shapeId);
                    rows.number(point.sequence());
                    rows.number(point.latitude());
                    rows.number(point.longitude());
                    rows.endRow();
                }
            }
        }
    }

    private static Schedule loadVersion(Connection connection, long versionId, StationGroups stationGroups)
            throws SQLException {
        Map<String, Stop> stopsById = loadStops(connection, versionId);
        Map<String, Route> routesById = loadRoutes(connection, versionId);
        Map<String, Trip> tripsById = loadTrips(connection, versionId);
        Map<String, List<StopTime>> stopTimesByTripId = loadStopTimes(connection, versionId, tripsById, stopsById);
        Map<String, ServiceCalendar> calendarsByServiceId = loadCalendars(connection, versionId);
        List<ServiceChange> serviceChanges = loadServiceChanges(connection, versionId);
        List<Transfer> transfers = loadTransfers(connection, versionId);
        Map<String, StationDetails> detailsByStationId = loadStationDetails(connection, versionId);
        Map<String, List<ShapePoint>> shapePointsByShapeId = loadShapes(connection, versionId);
        return new Schedule(stopsById, routesById, tripsById, stopTimesByTripId,
                calendarsByServiceId, serviceChanges, transfers, detailsByStationId, shapePointsByShapeId,
                stationGroups);
    }

    private static ResultSet selectVersionRows(PreparedStatement statement, long versionId) throws SQLException {
        statement.setFetchSize(FETCH_SIZE);
        statement.setLong(1, versionId);
        return statement.executeQuery();
    }

    private static Map<String, Stop> loadStops(Connection connection, long versionId) throws SQLException {
        Map<String, Stop> stopsById = new HashMap<>();
        String sql = "SELECT stop_id, name, latitude, longitude, parent_station_id FROM stops WHERE version_id = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = selectVersionRows(statement, versionId)) {
            while (rows.next()) {
                Stop stop = new Stop(
                        rows.getString("stop_id"),
                        rows.getString("name"),
                        rows.getDouble("latitude"),
                        rows.getDouble("longitude"),
                        rows.getString("parent_station_id"));
                stopsById.put(stop.stopId(), stop);
            }
        }
        return stopsById;
    }

    private static Map<String, Route> loadRoutes(Connection connection, long versionId) throws SQLException {
        Map<String, Route> routesById = new HashMap<>();
        String sql = "SELECT route_id, short_name, long_name, color, text_color FROM routes WHERE version_id = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = selectVersionRows(statement, versionId)) {
            while (rows.next()) {
                Route route = new Route(
                        rows.getString("route_id"),
                        rows.getString("short_name"),
                        rows.getString("long_name"),
                        rows.getString("color"),
                        rows.getString("text_color"));
                routesById.put(route.routeId(), route);
            }
        }
        return routesById;
    }

    private static Map<String, Trip> loadTrips(Connection connection, long versionId) throws SQLException {
        Map<String, Trip> tripsById = new HashMap<>();
        String sql = "SELECT trip_id, route_id, service_id, headsign, direction, shape_id FROM trips WHERE version_id = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = selectVersionRows(statement, versionId)) {
            while (rows.next()) {
                Trip trip = new Trip(
                        rows.getString("trip_id"),
                        rows.getString("route_id"),
                        rows.getString("service_id"),
                        rows.getString("headsign"),
                        Direction.valueOf(rows.getString("direction")),
                        rows.getString("shape_id"));
                tripsById.put(trip.tripId(), trip);
            }
        }
        return tripsById;
    }

    private static Map<String, List<StopTime>> loadStopTimes(
            Connection connection, long versionId, Map<String, Trip> tripsById, Map<String, Stop> stopsById)
            throws SQLException {
        Map<String, List<StopTime>> stopTimesByTripId = new HashMap<>();
        String sql = """
                SELECT trip_id, stop_sequence, stop_id, arrival_seconds, departure_seconds
                FROM stop_times WHERE version_id = ?""";
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = selectVersionRows(statement, versionId)) {
            while (rows.next()) {
                // Reusing the Trip's and Stop's own ID strings, like ScheduleParser does, saves two copies per row.
                Trip trip = tripsById.get(rows.getString("trip_id"));
                Stop stop = stopsById.get(rows.getString("stop_id"));
                StopTime stopTime = new StopTime(
                        trip.tripId(),
                        stop.stopId(),
                        rows.getInt("stop_sequence"),
                        rows.getInt("arrival_seconds"),
                        rows.getInt("departure_seconds"));
                List<StopTime> tripStopTimes = stopTimesByTripId.get(trip.tripId());
                if (tripStopTimes == null) {
                    tripStopTimes = new ArrayList<>();
                    stopTimesByTripId.put(trip.tripId(), tripStopTimes);
                }
                tripStopTimes.add(stopTime);
            }
        }
        return stopTimesByTripId;
    }

    private static Map<String, ServiceCalendar> loadCalendars(Connection connection, long versionId) throws SQLException {
        Map<String, ServiceCalendar> calendarsByServiceId = new HashMap<>();
        String sql = """
                SELECT service_id, monday, tuesday, wednesday, thursday, friday, saturday, sunday,
                       start_date, end_date
                FROM service_calendars WHERE version_id = ?""";
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = selectVersionRows(statement, versionId)) {
            while (rows.next()) {
                ServiceCalendar calendar = new ServiceCalendar(
                        rows.getString("service_id"),
                        readDaysOfWeek(rows),
                        rows.getObject("start_date", LocalDate.class),
                        rows.getObject("end_date", LocalDate.class));
                calendarsByServiceId.put(calendar.serviceId(), calendar);
            }
        }
        return calendarsByServiceId;
    }

    // The day columns are named "monday" through "sunday", like in calendar.txt.
    private static Set<DayOfWeek> readDaysOfWeek(ResultSet row) throws SQLException {
        Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
        for (DayOfWeek day : DayOfWeek.values()) {
            String columnName = day.name().toLowerCase();
            if (row.getBoolean(columnName)) {
                days.add(day);
            }
        }
        return days;
    }

    private static List<ServiceChange> loadServiceChanges(Connection connection, long versionId) throws SQLException {
        List<ServiceChange> serviceChanges = new ArrayList<>();
        String sql = "SELECT service_id, change_date, change_type FROM service_changes WHERE version_id = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = selectVersionRows(statement, versionId)) {
            while (rows.next()) {
                serviceChanges.add(new ServiceChange(
                        rows.getString("service_id"),
                        rows.getObject("change_date", LocalDate.class),
                        ServiceChangeType.valueOf(rows.getString("change_type"))));
            }
        }
        return serviceChanges;
    }

    private static List<Transfer> loadTransfers(Connection connection, long versionId) throws SQLException {
        List<Transfer> transfers = new ArrayList<>();
        String sql = "SELECT from_stop_id, to_stop_id, min_transfer_seconds FROM transfers WHERE version_id = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = selectVersionRows(statement, versionId)) {
            while (rows.next()) {
                transfers.add(new Transfer(
                        rows.getString("from_stop_id"),
                        rows.getString("to_stop_id"),
                        rows.getInt("min_transfer_seconds")));
            }
        }
        return transfers;
    }

    private static Map<String, StationDetails> loadStationDetails(Connection connection, long versionId) throws SQLException {
        Map<String, StationDetails> detailsByStationId = new HashMap<>();
        String sql = "SELECT station_id, complex_id, north_label, south_label FROM station_details WHERE version_id = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = selectVersionRows(statement, versionId)) {
            while (rows.next()) {
                StationDetails details = new StationDetails(
                        rows.getString("station_id"),
                        rows.getString("complex_id"),
                        rows.getString("north_label"),
                        rows.getString("south_label"));
                detailsByStationId.put(details.stationId(), details);
            }
        }
        return detailsByStationId;
    }

    private static Map<String, List<ShapePoint>> loadShapes(Connection connection, long versionId) throws SQLException {
        Map<String, List<ShapePoint>> shapePointsByShapeId = new HashMap<>();
        String sql = "SELECT shape_id, sequence, latitude, longitude FROM shapes WHERE version_id = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = selectVersionRows(statement, versionId)) {
            while (rows.next()) {
                String shapeId = rows.getString("shape_id");
                ShapePoint point = new ShapePoint(
                        rows.getInt("sequence"),
                        rows.getDouble("latitude"),
                        rows.getDouble("longitude"));
                List<ShapePoint> points = shapePointsByShapeId.get(shapeId);
                if (points == null) {
                    points = new ArrayList<>();
                    shapePointsByShapeId.put(shapeId, points);
                }
                points.add(point);
            }
        }
        return shapePointsByShapeId;
    }
}
