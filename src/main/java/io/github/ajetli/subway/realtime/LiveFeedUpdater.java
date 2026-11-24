package io.github.ajetli.subway.realtime;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Downloads every live feed and keeps the newest good snapshot of each in memory.
 * Live data is replaced every few seconds, so it never goes to disk. A failed download keeps the previous snapshot.
 */
public class LiveFeedUpdater {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private final HttpClient httpClient;

    // ConcurrentHashMap: the timer thread writes here while other threads (later, web requests) read.
    private final Map<LiveFeed, LiveFeedSnapshot> latestSnapshots = new ConcurrentHashMap<>();

    public LiveFeedUpdater(HttpClient httpClient) {
        this.httpClient = httpClient;
    }

    public Optional<LiveFeedSnapshot> latestSnapshot(LiveFeed feed) {
        return Optional.ofNullable(latestSnapshots.get(feed));
    }

    public void refreshAllFeeds() {
        for (LiveFeed feed : LiveFeed.values()) {
            refreshFeed(feed);
        }
        printSummary();
    }

    private void refreshFeed(LiveFeed feed) {
        // This runs on a timer. An exception that escaped would silently cancel every future run, so nothing escapes.
        try {
            byte[] feedBytes = download(feed);
            LiveFeedSnapshot snapshot = LiveFeedParser.parse(feed, feedBytes);
            latestSnapshots.put(feed, snapshot);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            System.err.println("Live feed " + feed + " failed, keeping the previous snapshot: " + e.getMessage());
        }
    }

    private byte[] download(LiveFeed feed) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(feed.url())
                .timeout(REQUEST_TIMEOUT)
                .GET()
                .build();
        HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) {
            throw new IOException("HTTP status " + response.statusCode());
        }
        return response.body();
    }

    private void printSummary() {
        StringBuilder summary = new StringBuilder("Live trains:");
        Instant now = Instant.now();
        for (LiveFeed feed : LiveFeed.values()) {
            LiveFeedSnapshot snapshot = latestSnapshots.get(feed);
            if (snapshot == null) {
                summary.append(" ").append(feed).append("=none");
                continue;
            }
            long ageSeconds = Duration.between(snapshot.feedTimestamp(), now).toSeconds();
            summary.append(" ").append(feed).append("=").append(snapshot.trips().size())
                    .append(" (").append(ageSeconds).append("s old)");
        }
        System.out.println(summary);
    }
}
