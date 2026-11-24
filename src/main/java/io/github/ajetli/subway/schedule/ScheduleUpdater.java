package io.github.ajetli.subway.schedule;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * Keeps the schedule the app is using, and swaps in a new version when one downloads cleanly.
 * Two versions stay on disk: the one in use, and the one before it as a fallback.
 */
public class ScheduleUpdater {

    private static final int VERSIONS_TO_KEEP = 2;

    private final ScheduleDownloader downloader;

    // volatile: the refresh timer replaces this on its own thread, and every other thread must see the new value right away.
    private volatile Schedule currentSchedule;

    public ScheduleUpdater(ScheduleDownloader downloader) {
        this.downloader = downloader;
    }

    public Schedule currentSchedule() {
        return currentSchedule;
    }

    /** Loads the newest readable version on disk. Downloads one only if there is none. */
    public void loadAtStartup() throws IOException, InterruptedException {
        List<Path> versions = downloader.listVersionsNewestFirst();
        for (Path version : versions) {
            boolean loaded = tryToLoad(version);
            if (loaded) {
                return;
            }
        }

        System.out.println("No schedule on disk. Downloading one.");
        Path firstVersion = downloader.downloadNewVersion();
        currentSchedule = ScheduleParser.parse(firstVersion);
        System.out.println("Loaded schedule " + firstVersion.getFileName());
    }

    /**
     * Downloads a new version and switches to it, then deletes all but the newest two.
     * If the download or its contents are bad, it's deleted and the current schedule stays.
     */
    public void downloadAndSwitch() {
        // This runs on a timer. An exception that escaped would silently cancel every future run, so nothing escapes.
        try {
            Path newVersion = downloader.downloadNewVersion();
            boolean loaded = tryToLoad(newVersion);
            if (loaded) {
                downloader.deleteAllButNewest(VERSIONS_TO_KEEP);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            System.err.println("Schedule refresh failed, keeping the current schedule: " + e.getMessage());
        }
    }

    private boolean tryToLoad(Path version) throws IOException {
        try {
            currentSchedule = ScheduleParser.parse(version);
            System.out.println("Loaded schedule " + version.getFileName());
            return true;
        } catch (IOException e) {
            System.err.println("Deleting unreadable schedule " + version.getFileName() + ": " + e.getMessage());
            downloader.deleteVersion(version);
            return false;
        }
    }
}
