package io.github.ajetli.subway.schedule;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Saves copies of MTA's supplemented schedule zip in one folder and deletes old copies.
 * Each copy is one "version", named by its download time.
 */
public class ScheduleDownloader {

    private static final URI SUPPLEMENTED_SCHEDULE_URL =
            URI.create("https://rrgtfsfeeds.s3.amazonaws.com/gtfs_supplemented.zip");
    private static final Duration DOWNLOAD_TIMEOUT = Duration.ofMinutes(2);

    private static final String VERSION_PREFIX = "gtfs_supplemented-";
    private static final String VERSION_SUFFIX = ".zip";
    private static final String PARTIAL_SUFFIX = ".part";

    // UTC with fixed-width digits, so sorting file names also sorts versions by download time.
    private static final DateTimeFormatter VERSION_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    private final HttpClient httpClient;
    private final Path scheduleFolder;

    public ScheduleDownloader(HttpClient httpClient, Path scheduleFolder) {
        this.httpClient = httpClient;
        this.scheduleFolder = scheduleFolder;
    }

    public Path downloadNewVersion() throws IOException, InterruptedException {
        Files.createDirectories(scheduleFolder);
        String versionName = VERSION_PREFIX + VERSION_TIMESTAMP.format(Instant.now());
        Path partialFile = scheduleFolder.resolve(versionName + PARTIAL_SUFFIX);
        Path versionFile = scheduleFolder.resolve(versionName + VERSION_SUFFIX);

        HttpRequest request = HttpRequest.newBuilder(SUPPLEMENTED_SCHEDULE_URL)
                .timeout(DOWNLOAD_TIMEOUT)
                .GET()
                .build();
        HttpResponse<Path> response = httpClient.send(request, HttpResponse.BodyHandlers.ofFile(partialFile));

        if (response.statusCode() != 200) {
            Files.deleteIfExists(partialFile);
            throw new IOException("Schedule download failed with HTTP status " + response.statusCode());
        }

        // Renaming only a finished download means a crash halfway never leaves a cut-off zip that looks like a version.
        Files.move(partialFile, versionFile, StandardCopyOption.ATOMIC_MOVE);
        return versionFile;
    }

    public List<Path> listVersionsNewestFirst() throws IOException {
        List<Path> versions = listFilesEndingWith(VERSION_SUFFIX);
        versions.sort(Comparator.reverseOrder());
        return versions;
    }

    public void deleteVersion(Path version) throws IOException {
        Files.deleteIfExists(version);
    }

    public void deleteAllButNewest(int versionsToKeep) throws IOException {
        List<Path> versions = listVersionsNewestFirst();
        for (int index = versionsToKeep; index < versions.size(); index++) {
            Files.delete(versions.get(index));
        }
        deleteLeftoverPartialDownloads();
    }

    private void deleteLeftoverPartialDownloads() throws IOException {
        List<Path> partialFiles = listFilesEndingWith(PARTIAL_SUFFIX);
        for (Path partialFile : partialFiles) {
            Files.delete(partialFile);
        }
    }

    private List<Path> listFilesEndingWith(String suffix) throws IOException {
        List<Path> files = new ArrayList<>();
        if (!Files.isDirectory(scheduleFolder)) {
            return files;
        }
        String pattern = VERSION_PREFIX + "*" + suffix;
        try (DirectoryStream<Path> matchingFiles = Files.newDirectoryStream(scheduleFolder, pattern)) {
            for (Path file : matchingFiles) {
                files.add(file);
            }
        }
        return files;
    }
}
