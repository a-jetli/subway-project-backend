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
        store = new ScheduleStore(database.config());
        ScheduleDownloader downloader = server.downloaderInto(downloadFolder);
        updater = new ScheduleUpdater(downloader, store);
    }

    @AfterEach
    void tearDown() throws Exception {
        server.close();
        database.close();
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

        updater.downloadAndSwitch();
        updater.downloadAndSwitch();

        assertNotSame(first, updater.currentSchedule());
        assertEquals(2, store.listVersionIdsNewestFirst().size());
    }

    @Test
    void aFailedCleanupLogsThatTheSwitchAlreadyHappened() throws Exception {
        ScheduleStore failingDeleteStore = new ScheduleStore(database.config()) {
            @Override
            public void deleteAllButNewest(int versionsToKeep) throws SQLException {
                throw new SQLException("delete failed");
            }
        };
        ScheduleUpdater updaterWithFailingDelete = new ScheduleUpdater(
                server.downloaderInto(downloadFolder), failingDeleteStore);
        updaterWithFailingDelete.loadAtStartup();
        Schedule first = updaterWithFailingDelete.currentSchedule();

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

    private void assertDownloadFolderIsEmpty() throws Exception {
        try (var files = Files.list(downloadFolder)) {
            assertEquals(0, files.count());
        }
    }
}
