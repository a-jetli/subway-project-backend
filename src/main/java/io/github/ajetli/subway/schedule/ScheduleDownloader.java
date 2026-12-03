package io.github.ajetli.subway.schedule;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Downloads the schedule zip and MTA's stations file into a folder. The files only live there until
 * they're parsed and saved to Postgres, then the caller deletes them.
 */
public class ScheduleDownloader {

    public static final URI MTA_SUPPLEMENTED_SCHEDULE_URL =
            URI.create("https://rrgtfsfeeds.s3.amazonaws.com/gtfs_supplemented.zip");

    /** The "MTA Subway Stations" dataset on New York's open data site: complexes and platform sign text. */
    public static final URI MTA_STATIONS_URL =
            URI.create("https://data.ny.gov/api/views/39hk-dx4f/rows.csv?accessType=DOWNLOAD");

    private static final Duration DOWNLOAD_TIMEOUT = Duration.ofMinutes(2);
    private static final DateTimeFormatter FILE_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    private final HttpClient httpClient;
    private final Duration downloadTimeout;
    private final URI scheduleUrl;
    private final URI stationsUrl;
    private final Path downloadFolder;

    public ScheduleDownloader(HttpClient httpClient, URI scheduleUrl, URI stationsUrl, Path downloadFolder) {
        this(httpClient, scheduleUrl, stationsUrl, downloadFolder, DOWNLOAD_TIMEOUT);
    }

    ScheduleDownloader(HttpClient httpClient, URI scheduleUrl, URI stationsUrl, Path downloadFolder,
            Duration downloadTimeout) {
        this.httpClient = httpClient;
        this.downloadTimeout = downloadTimeout;
        this.scheduleUrl = scheduleUrl;
        this.stationsUrl = stationsUrl;
        this.downloadFolder = downloadFolder;
    }

    /** Downloads both files, named by the download time, like gtfs_supplemented-20261126T101500Z.zip. */
    public ScheduleFiles download() throws IOException, InterruptedException {
        Files.createDirectories(downloadFolder);
        deleteLeftoverDownloads();
        String timestamp = FILE_TIMESTAMP.format(Instant.now());
        Path zipFile = downloadTo(scheduleUrl, downloadFolder.resolve("gtfs_supplemented-" + timestamp + ".zip"));
        try {
            Path stationsFile = downloadTo(stationsUrl, downloadFolder.resolve("mta_stations-" + timestamp + ".csv"));
            return new ScheduleFiles(zipFile, stationsFile);
        } catch (IOException | InterruptedException e) {
            Files.deleteIfExists(zipFile);
            throw e;
        }
    }

    public void delete(ScheduleFiles files) throws IOException {
        Files.deleteIfExists(files.zipFile());
        Files.deleteIfExists(files.stationsFile());
    }

    private Path downloadTo(URI url, Path file) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(url)
                .timeout(downloadTimeout)
                .GET()
                .build();
        try {
            HttpResponse<Path> response = downloadResponse(request, file);
            if (response.statusCode() != 200) {
                throw new IOException("Download of " + url + " failed with HTTP status " + response.statusCode());
            }
            return file;
        } catch (IOException | InterruptedException e) {
            Files.deleteIfExists(file);
            throw e;
        }
    }

    private HttpResponse<Path> downloadResponse(HttpRequest request, Path file) throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<Path>> download = httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofFile(file));
        try {
            return download.get(downloadTimeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            download.cancel(true);
            throw new IOException("Download of " + request.uri() + " timed out", e);
        } catch (InterruptedException e) {
            download.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            throw new IOException("Download of " + request.uri() + " failed", e.getCause());
        }
    }

    // A crash between download and delete leaves files behind. The folder holds nothing else, so the next download clears it.
    private void deleteLeftoverDownloads() throws IOException {
        try (DirectoryStream<Path> leftovers = Files.newDirectoryStream(downloadFolder)) {
            for (Path leftover : leftovers) {
                if (Files.isRegularFile(leftover)) {
                    Files.delete(leftover);
                }
            }
        }
    }
}
