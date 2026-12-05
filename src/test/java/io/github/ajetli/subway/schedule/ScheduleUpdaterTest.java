package io.github.ajetli.subway.schedule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.ajetli.subway.TestDatabase;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScheduleUpdaterTest {

    @TempDir
    Path downloadFolder;

    private TestDatabase database;
    private FakeScheduleServer server;
    private ScheduleStore store;
    private ScheduleUpdater updater;

    @BeforeEach
    void setUp() throws Exception {
        database = TestDatabase.create();
        server = new FakeScheduleServer();
        server.respondWith(200, TestScheduleZip.toBytes(TestScheduleZip.validFiles()));
        store = new ScheduleStore(database.config(), StationGroups.empty());
        ScheduleDownloader downloader = server.downloaderInto(downloadFolder);
        updater = new ScheduleUpdater(downloader, store);
    }

    @AfterEach
    void tearDown() throws Exception {
        // Without Postgres, TestDatabase.create() skips the test before setup finishes, so these can still be null.
        if (server != null) {
            server.close();
        }
        if (database != null) {
            database.close();
        }
    }

    @Test
    void anEmptyDatabaseGetsADownloadedVersionAndTheZipIsDeleted() throws Exception {
        updater.loadAtStartup();

        assertEquals(1, server.requestCount());
        assertEquals(1, store.listVersionIdsNewestFirst().size());
        assertEquals(1, updater.currentSchedule().tripCount());
        assertDownloadFolderIsEmpty();
    }

    @Test
    void aStoredVersionLoadsWithoutDownloading() throws Exception {
        updater.loadAtStartup();
        ScheduleUpdater restartedUpdater = new ScheduleUpdater(
                server.downloaderInto(downloadFolder), store);

        restartedUpdater.loadAtStartup();

        assertEquals(1, server.requestCount());
        assertEquals(1, restartedUpdater.currentSchedule().tripCount());
    }

    @Test
    void aBrokenDownloadKeepsTheCurrentScheduleAndSavesNothing() throws Exception {
        updater.loadAtStartup();
        Schedule before = updater.currentSchedule();
        server.respondWith(200, "not a zip".getBytes(StandardCharsets.UTF_8));

        updater.downloadAndSwitch();

        assertSame(before, updater.currentSchedule());
        assertEquals(1, store.listVersionIdsNewestFirst().size());
        assertDownloadFolderIsEmpty();
    }

    @Test
    void refreshesSwitchToTheNewVersionAndKeepTwo() throws Exception {
        updater.loadAtStartup();
        Schedule first = updater.currentSchedule();

        server.respondWith(200, TestScheduleZip.toBytes(filesWithTransfers(2)));
        updater.downloadAndSwitch();
        server.respondWith(200, TestScheduleZip.toBytes(filesWithTransfers(3)));
        updater.downloadAndSwitch();

        assertNotSame(first, updater.currentSchedule());
        assertEquals(3, updater.currentSchedule().transferCount());
        assertEquals(2, store.listVersionIdsNewestFirst().size());
    }

    @Test
    void anUnchangedDownloadSavesNothingAndKeepsTheOlderVersion() throws Exception {
        updater.loadAtStartup();
        server.respondWith(200, TestScheduleZip.toBytes(filesWithTransfers(2)));
        updater.downloadAndSwitch();
        Schedule changed = updater.currentSchedule();
        List<Long> versionsBefore = store.listVersionIdsNewestFirst();

        updater.downloadAndSwitch();

        assertSame(changed, updater.currentSchedule());
        assertEquals(versionsBefore, store.listVersionIdsNewestFirst());
        assertEquals(2, versionsBefore.size());
        assertDownloadFolderIsEmpty();
    }

    @Test
    void startupDownloadsAFreshScheduleWhenTheNewestSavedVersionHasNoShapes() throws Exception {
        updater.loadAtStartup();
        // Simulate an older saved version created before the shapes table existed.
        database.execute("DELETE FROM shapes");
        assertFalse(store.newestVersionHasShapes());

        ScheduleUpdater restartedUpdater = new ScheduleUpdater(server.downloaderInto(downloadFolder), store);
        restartedUpdater.loadAtStartup();

        assertEquals(2, server.requestCount());
        assertEquals(2, store.listVersionIdsNewestFirst().size());
        assertTrue(store.newestVersionHasShapes());
        assertEquals(5, restartedUpdater.currentSchedule().shapePointCount());
    }

    @Test
    void refreshDoesNotSkipMatchingHashWhenTheNewestSavedVersionHasNoShapes() throws Exception {
        updater.loadAtStartup();
        // Same content hash as what the server still returns, but with no shapes rows.
        database.execute("DELETE FROM shapes");
        assertFalse(store.newestVersionHasShapes());

        updater.downloadAndSwitch();

        assertEquals(2, store.listVersionIdsNewestFirst().size());
        assertTrue(store.newestVersionHasShapes());
        assertEquals(5, updater.currentSchedule().shapePointCount());

        // Now that the newest version has shapes, an identical download is skipped again.
        List<Long> versionsAfterUpgrade = store.listVersionIdsNewestFirst();
        updater.downloadAndSwitch();
        assertEquals(versionsAfterUpgrade, store.listVersionIdsNewestFirst());
    }

    @Test
    void aFailedCleanupLogsThatTheSwitchAlreadyHappened() throws Exception {
        ScheduleStore failingDeleteStore = new ScheduleStore(database.config(), StationGroups.empty()) {
            @Override
            public void deleteAllButNewest(int versionsToKeep) throws SQLException {
                throw new SQLException("delete failed");
            }
        };
        ScheduleUpdater updaterWithFailingDelete = new ScheduleUpdater(
                server.downloaderInto(downloadFolder), failingDeleteStore);
        updaterWithFailingDelete.loadAtStartup();
        Schedule first = updaterWithFailingDelete.currentSchedule();
        server.respondWith(200, TestScheduleZip.toBytes(filesWithTransfers(2)));

        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream originalErr = System.err;
        try (PrintStream capturedErr = new PrintStream(errBytes, true, StandardCharsets.UTF_8)) {
            System.setErr(capturedErr);
            updaterWithFailingDelete.downloadAndSwitch();
        } finally {
            System.setErr(originalErr);
        }

        assertNotSame(first, updaterWithFailingDelete.currentSchedule());
        String log = errBytes.toString(StandardCharsets.UTF_8);
        assertFalse(log.contains("keeping the current schedule"));
        assertTrue(log.contains("delete failed"));
    }

    /** Valid files with the first transferCount of three transfer rows, so each count makes a different zip. */
    private static Map<String, String> filesWithTransfers(int transferCount) {
        List<String> rows = List.of("101,101,2,180", "103,103,2,120", "101,103,2,300");
        StringBuilder transfers = new StringBuilder("from_stop_id,to_stop_id,transfer_type,min_transfer_time\n");
        for (String row : rows.subList(0, transferCount)) {
            transfers.append(row).append("\n");
        }
        Map<String, String> files = TestScheduleZip.validFiles();
        files.put("transfers.txt", transfers.toString());
        return files;
    }

    private void assertDownloadFolderIsEmpty() throws Exception {
        try (var files = Files.list(downloadFolder)) {
            assertEquals(0, files.count());
        }
    }
}
