package io.github.ajetli.subway.schedule;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import io.github.ajetli.subway.TestHttpServer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ScheduleDownloaderTest {

    @TempDir
    Path downloadFolder;

    private FakeScheduleServer server;
    private ScheduleDownloader downloader;

    @BeforeEach
    void startServer() throws Exception {
        server = new FakeScheduleServer();
        downloader = server.downloaderInto(downloadFolder);
    }

    @AfterEach
    void stopServer() {
        server.close();
    }

    @Test
    void aStalledScheduleBodyTimesOutAndDeletesThePartialFile() throws Exception {
        checkStalledBody("/schedule.zip");
    }

    @Test
    void aStalledStationsBodyTimesOutAndDeletesBothFiles() throws Exception {
        checkStalledBody("/stations.csv");
    }

    private void checkStalledBody(String stalledPath) throws Exception {
        try (TestHttpServer stalledServer = TestHttpServer.stalledBody(stalledPath);
                HttpClient client = HttpClient.newHttpClient()) {
            URI baseUrl = stalledServer.url();
            ScheduleDownloader stalledDownloader = new ScheduleDownloader(client, baseUrl.resolve("/schedule.zip"),
                    baseUrl.resolve("/stations.csv"), downloadFolder, Duration.ofMillis(500));

            assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
                    assertThrows(IOException.class, stalledDownloader::download));

            assertFolderIsEmpty();
        }
    }

    @Test
    void savesBothDownloadsInTheFolder() throws Exception {
        byte[] zipBytes = "zip contents".getBytes(StandardCharsets.UTF_8);
        server.respondWith(200, zipBytes);

        ScheduleFiles files = downloader.download();

        assertEquals(downloadFolder, files.zipFile().getParent());
        assertTrue(files.zipFile().getFileName().toString().startsWith("gtfs_supplemented-"));
        assertArrayEquals(zipBytes, Files.readAllBytes(files.zipFile()));
        assertEquals(TestScheduleZip.STATIONS_CSV, Files.readString(files.stationsFile()));
    }

    @Test
    void aFailedDownloadLeavesNoFile() throws Exception {
        server.respondWith(500, new byte[0]);

        assertThrows(IOException.class, () -> downloader.download());

        assertFolderIsEmpty();
    }

    @Test
    void deletesLeftoversFromEarlierDownloads() throws Exception {
        Path leftover = Files.writeString(downloadFolder.resolve("gtfs_supplemented-20261123T080000Z.zip"), "old");
        server.respondWith(200, "new".getBytes(StandardCharsets.UTF_8));

        downloader.download();

        assertFalse(Files.exists(leftover));
    }

    private void assertFolderIsEmpty() throws IOException {
        try (var files = Files.list(downloadFolder)) {
            assertEquals(0, files.count());
        }
    }
}
