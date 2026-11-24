package io.github.ajetli.subway.schedule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScheduleDownloaderTest {

    @TempDir
    Path scheduleFolder;

    @Test
    void listsVersionsNewestFirst() throws Exception {
        Path oldest = createFile("gtfs_supplemented-20261123T080000Z.zip");
        Path newest = createFile("gtfs_supplemented-20261123T100000Z.zip");
        Path middle = createFile("gtfs_supplemented-20261123T090000Z.zip");
        ScheduleDownloader downloader = new ScheduleDownloader(HttpClient.newHttpClient(), scheduleFolder);

        List<Path> versions = downloader.listVersionsNewestFirst();

        assertEquals(List.of(newest, middle, oldest), versions);
    }

    @Test
    void purgeKeepsOnlyTheNewestTwoVersions() throws Exception {
        Path oldest = createFile("gtfs_supplemented-20261123T080000Z.zip");
        Path middle = createFile("gtfs_supplemented-20261123T090000Z.zip");
        Path newest = createFile("gtfs_supplemented-20261123T100000Z.zip");
        ScheduleDownloader downloader = new ScheduleDownloader(HttpClient.newHttpClient(), scheduleFolder);

        downloader.deleteAllButNewest(2);

        assertEquals(List.of(newest, middle), downloader.listVersionsNewestFirst());
        assertFalse(Files.exists(oldest));
    }

    @Test
    void purgeAlsoDeletesHalfFinishedDownloads() throws Exception {
        createFile("gtfs_supplemented-20261123T100000Z.zip");
        Path leftover = createFile("gtfs_supplemented-20261123T110000Z.part");
        ScheduleDownloader downloader = new ScheduleDownloader(HttpClient.newHttpClient(), scheduleFolder);

        downloader.deleteAllButNewest(2);

        assertFalse(Files.exists(leftover));
    }

    @Test
    void anEmptyOrMissingFolderHasNoVersions() throws Exception {
        Path missingFolder = scheduleFolder.resolve("does-not-exist");
        ScheduleDownloader downloader = new ScheduleDownloader(HttpClient.newHttpClient(), missingFolder);

        assertEquals(List.of(), downloader.listVersionsNewestFirst());
    }

    private Path createFile(String name) throws Exception {
        return Files.writeString(scheduleFolder.resolve(name), "placeholder");
    }
}
