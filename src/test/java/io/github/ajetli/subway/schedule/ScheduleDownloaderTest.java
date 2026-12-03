package io.github.ajetli.subway.schedule;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
        HttpServer stalledServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        CountDownLatch releaseBody = new CountDownLatch(1);
        ExecutorService executor = Executors.newCachedThreadPool();
        stalledServer.setExecutor(executor);
        stalledServer.createContext("/", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 100);
                exchange.getResponseBody().write(new byte[1]);
                exchange.getResponseBody().flush();
                if (exchange.getRequestURI().getPath().equals(stalledPath)) {
                    try {
                        releaseBody.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                } else {
                    exchange.getResponseBody().write(new byte[99]);
                }
            }
        });
        stalledServer.start();
        try (HttpClient client = HttpClient.newHttpClient()) {
            URI baseUrl = URI.create("http://127.0.0.1:" + stalledServer.getAddress().getPort());
            ScheduleDownloader stalledDownloader = new ScheduleDownloader(client, baseUrl.resolve("/schedule.zip"),
                    baseUrl.resolve("/stations.csv"), downloadFolder, Duration.ofMillis(500));

            assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
                    assertThrows(IOException.class, stalledDownloader::download));

            assertFolderIsEmpty();
        } finally {
            releaseBody.countDown();
            stalledServer.stop(0);
            executor.shutdownNow();
            executor.close();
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
