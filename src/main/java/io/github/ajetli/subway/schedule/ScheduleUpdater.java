package io.github.ajetli.subway.schedule;

import java.io.IOException;
import java.sql.SQLException;
import java.util.Optional;

/**
 * Keeps the current schedule in memory and new versions in Postgres.
 * Postgres keeps the newest two versions: the one in use, and the one before it.
 */
public class ScheduleUpdater {

    private static final int VERSIONS_TO_KEEP = 2;

    private final ScheduleDownloader downloader;
    private final ScheduleStore store;

    // volatile: the refresh timer replaces this on its own thread, and every other thread must see the new value right away.
    private volatile Schedule currentSchedule;

    public ScheduleUpdater(ScheduleDownloader downloader, ScheduleStore store) {
        this.downloader = downloader;
        this.store = store;
    }

    public Schedule currentSchedule() {
        return currentSchedule;
    }

    /** Loads the newest version from Postgres. Downloads and saves one first only if Postgres has none. */
    public void loadAtStartup() throws IOException, InterruptedException, SQLException {
        Optional<Schedule> storedSchedule = store.loadNewestVersion();
        if (storedSchedule.isPresent()) {
            currentSchedule = storedSchedule.get();
            System.out.println("Loaded the newest schedule version from Postgres.");
            return;
        }
        System.out.println("Postgres has no schedule yet. Downloading one.");
        currentSchedule = downloadParseAndSave();
    }

    /**
     * Downloads a new version, saves it, and switches to it, then deletes all but the newest two.
     * If the download or its contents are bad, nothing is saved and the current schedule stays.
     */
    public void downloadAndSwitch() {
        // This runs on a timer. An exception that escaped would silently cancel every future run, so nothing escapes.
        try {
            currentSchedule = downloadParseAndSave();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        } catch (Exception e) {
            System.err.println("Schedule refresh failed, keeping the current schedule: " + e.getMessage());
            return;
        }
        try {
            store.deleteAllButNewest(VERSIONS_TO_KEEP);
        } catch (Exception e) {
            System.err.println("Switched to the new schedule, but deleting old versions failed: " + e.getMessage());
        }
    }

    private Schedule downloadParseAndSave() throws IOException, InterruptedException, SQLException {
        ScheduleFiles files = downloader.download();
        try {
            Schedule schedule = ScheduleParser.parse(files.zipFile(), files.stationsFile());
            String sourceFile = files.zipFile().getFileName().toString();
            long versionId = store.saveNewVersion(schedule, sourceFile);
            System.out.println("Saved " + sourceFile + " as schedule version " + versionId);
            return schedule;
        } finally {
            // Saved or broken, the files aren't needed anymore: Postgres is where versions live.
            downloader.delete(files);
        }
    }
}
