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

    /** Loads the newest version from Postgres. Downloads a fresh one if Postgres has none or it has no shapes. */
    public void loadAtStartup() throws IOException, InterruptedException, SQLException {
        if (store.newestVersionHasShapes()) {
            Optional<Schedule> storedSchedule = store.loadNewestVersion();
            if (storedSchedule.isPresent()) {
                currentSchedule = storedSchedule.get();
                System.out.println("Loaded the newest schedule version from Postgres.");
                return;
            }
        }
        System.out.println("Postgres has no schedule with shapes yet. Downloading one.");
        currentSchedule = downloadParseAndSave();
    }

    /**
     * Downloads a new version, saves it, and switches to it, then deletes all but the newest two.
     * If the download is the same as the newest saved version, nothing is saved: otherwise both kept versions
     * would be copies, and the older, different one would be deleted.
     * If the download or its contents are bad, nothing is saved and the current schedule stays.
     */
    public void downloadAndSwitch() {
        // This runs on a timer. An exception that escaped would silently cancel every future run, so nothing escapes.
        try {
            Optional<Schedule> changedSchedule = downloadAndSaveIfChanged();
            if (changedSchedule.isEmpty()) {
                System.out.println("Schedule unchanged since the newest saved version. Nothing saved.");
                return;
            }
            currentSchedule = changedSchedule.get();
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
            return parseAndSave(files, files.contentHash());
        } finally {
            // Saved or broken, the files aren't needed anymore: Postgres is where versions live.
            downloader.delete(files);
        }
    }

    private Optional<Schedule> downloadAndSaveIfChanged() throws IOException, InterruptedException, SQLException {
        ScheduleFiles files = downloader.download();
        try {
            String contentHash = files.contentHash();
            Optional<String> newestHash = store.findNewestContentHash();
            // Do not skip an identical hash if the newest saved version was saved before shapes existed.
            boolean unchanged = newestHash.isPresent()
                    && newestHash.get().equals(contentHash)
                    && store.newestVersionHasShapes();
            if (unchanged) {
                return Optional.empty();
            }
            return Optional.of(parseAndSave(files, contentHash));
        } finally {
            downloader.delete(files);
        }
    }

    private Schedule parseAndSave(ScheduleFiles files, String contentHash) throws IOException, SQLException {
        Schedule schedule = ScheduleParser.parse(files.zipFile(), files.stationsFile(), store.stationGroups());
        String sourceFile = files.zipFile().getFileName().toString();
        long versionId = store.saveNewVersion(schedule, sourceFile, contentHash);
        System.out.println("Saved " + sourceFile + " as schedule version " + versionId);
        return schedule;
    }
}
