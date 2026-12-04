package io.github.ajetli.subway.schedule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ajetli.subway.TestDatabase;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScheduleStoreTest {

    @TempDir
    Path tempFolder;

    private TestDatabase database;
    private ScheduleStore store;

    @BeforeEach
    void createDatabase() throws Exception {
        database = TestDatabase.create();
        store = new ScheduleStore(database.config());
    }

    @AfterEach
    void dropTables() throws Exception {
        // Without Postgres, TestDatabase.create() skips the test before setup finishes, so this can still be null.
        if (database != null) {
            database.close();
        }
    }

    @Test
    void loadsBackExactlyWhatItSaved() throws Exception {
        Map<String, String> files = TestScheduleZip.validFiles();
        // A comma and quotes in a name check that the bulk load escapes text correctly.
        files.put("trips.txt", """
                route_id,trip_id,service_id,trip_headsign,direction_id,shape_id
                1,LATE_NIGHT_1..S03R,Weekday,"South Ferry, ""Whitehall""\",1,1..S03R
                """);
        Schedule saved = parse(files);

        store.saveNewVersion(saved, "test.zip", "test-hash");
        Schedule loaded = store.loadNewestVersion().orElseThrow();

        assertEquals(new HashSet<>(saved.stops()), new HashSet<>(loaded.stops()));
        assertEquals(new HashSet<>(saved.routes()), new HashSet<>(loaded.routes()));
        assertEquals(new HashSet<>(saved.trips()), new HashSet<>(loaded.trips()));
        assertEquals(new HashSet<>(saved.calendars()), new HashSet<>(loaded.calendars()));
        assertEquals(saved.serviceChanges(), loaded.serviceChanges());
        assertEquals(saved.transfers(), loaded.transfers());
        assertEquals(saved.stopTimesForTrip("LATE_NIGHT_1..S03R"), loaded.stopTimesForTrip("LATE_NIGHT_1..S03R"));
        assertEquals("South Ferry, \"Whitehall\"", loaded.findTrip("LATE_NIGHT_1..S03R").orElseThrow().headsign());
        assertEquals(saved.findStationDetails("101"), loaded.findStationDetails("101"));
        assertEquals(saved.findComplex("294"), loaded.findComplex("294"));
    }

    @Test
    void anEmptyDatabaseHasNoVersion() throws Exception {
        Optional<Schedule> loaded = store.loadNewestVersion();

        assertTrue(loaded.isEmpty());
    }

    @Test
    void findsTheNewestVersionsContentHash() throws Exception {
        assertTrue(store.findNewestContentHash().isEmpty());
        Schedule schedule = parse(TestScheduleZip.validFiles());
        store.saveNewVersion(schedule, "older.zip", "older-hash");
        store.saveNewVersion(schedule, "newer.zip", "newer-hash");

        assertEquals(Optional.of("newer-hash"), store.findNewestContentHash());
    }

    @Test
    void loadsTheNewestVersion() throws Exception {
        store.saveNewVersion(parse(TestScheduleZip.validFiles()), "older.zip", "older-hash");
        Map<String, String> newerFiles = TestScheduleZip.validFiles();
        newerFiles.put("transfers.txt", """
                from_stop_id,to_stop_id,transfer_type,min_transfer_time
                101,101,2,180
                103,103,2,120
                """);
        store.saveNewVersion(parse(newerFiles), "newer.zip", "newer-hash");

        Schedule loaded = store.loadNewestVersion().orElseThrow();

        assertEquals(2, loaded.transferCount());
    }

    @Test
    void deletingOldVersionsRemovesTheirRowsFromEveryTable() throws Exception {
        Schedule schedule = parse(TestScheduleZip.validFiles());
        long firstVersion = store.saveNewVersion(schedule, "first.zip", "first-hash");
        long secondVersion = store.saveNewVersion(schedule, "second.zip", "second-hash");
        long thirdVersion = store.saveNewVersion(schedule, "third.zip", "third-hash");

        store.deleteAllButNewest(2);

        assertEquals(List.of(thirdVersion, secondVersion), store.listVersionIdsNewestFirst());
        assertTrue(firstVersion < secondVersion);
        long stopTimesPerVersion = schedule.stopTimeCount();
        assertEquals(2 * stopTimesPerVersion, database.countRows("stop_times"));
    }

    private Schedule parse(Map<String, String> files) throws Exception {
        Path zip = TestScheduleZip.write(tempFolder.resolve("schedule-" + System.nanoTime() + ".zip"), files);
        return ScheduleParser.parse(zip, TestScheduleZip.writeStations(tempFolder));
    }
}
