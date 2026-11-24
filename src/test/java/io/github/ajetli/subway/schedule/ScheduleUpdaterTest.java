package io.github.ajetli.subway.schedule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScheduleUpdaterTest {

    @TempDir
    Path scheduleFolder;

    @Test
    void fallsBackToTheOlderVersionWhenTheNewestIsCorrupt() throws Exception {
        Path olderGoodVersion = TestScheduleZip.write(
                scheduleFolder.resolve("gtfs_supplemented-20261123T080000Z.zip"), TestScheduleZip.validFiles());
        Path newerCorruptVersion = Files.writeString(
                scheduleFolder.resolve("gtfs_supplemented-20261123T090000Z.zip"), "this is not a zip");
        ScheduleDownloader downloader = new ScheduleDownloader(HttpClient.newHttpClient(), scheduleFolder);
        ScheduleUpdater updater = new ScheduleUpdater(downloader);

        updater.loadAtStartup();

        assertEquals(1, updater.currentSchedule().tripCount());
        assertFalse(Files.exists(newerCorruptVersion));
        assertEquals(List.of(olderGoodVersion), downloader.listVersionsNewestFirst());
    }
}
