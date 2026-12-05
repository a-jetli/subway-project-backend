package io.github.ajetli.subway.realtime;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Downloads every live feed and keeps the newest good snapshot of each in memory.
 * Each train's last known position also goes to Postgres through LivePositionStore, so it survives a restart.
 * A failed download keeps the previous snapshot until it's older than FORGET_AFTER.
 */
public class LiveFeedUpdater {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    // How long old live data is kept: a snapshot from a feed that keeps failing, and the position
    // of a train no feed lists anymore (usually a run that finished).
    private static final Duration FORGET_AFTER = Duration.ofMinutes(10);
    private static final Duration MAX_CLOCK_DIFFERENCE = Duration.ofMinutes(1);

    private final HttpClient httpClient;
    private final Duration requestTimeout;
    private final LivePositionStore positionStore;

    // The timer thread writes here while the API request threads read.
    private final Map<LiveFeed, LiveFeedSnapshot> latestSnapshots = new ConcurrentHashMap<>();

    public LiveFeedUpdater(HttpClient httpClient, LivePositionStore positionStore) {
        this(httpClient, positionStore, REQUEST_TIMEOUT);
    }

    LiveFeedUpdater(HttpClient httpClient, LivePositionStore positionStore, Duration requestTimeout) {
        this.httpClient = httpClient;
        this.positionStore = positionStore;
        this.requestTimeout = requestTimeout;
    }

    public Optional<LiveFeedSnapshot> latestSnapshot(LiveFeed feed) {
        return Optional.ofNullable(latestSnapshots.get(feed));
    }

    /** A copy of the newest good snapshot of each feed. A feed with no good snapshot is missing from the map. */
    public Map<LiveFeed, LiveFeedSnapshot> latestSnapshots() {
        return Map.copyOf(latestSnapshots);
    }

    /** Every train in the newest snapshot of every feed. */
    public List<LiveTrip> allLiveTrips() {
        List<LiveTrip> trips = new ArrayList<>();
        for (LiveFeedSnapshot snapshot : latestSnapshots.values()) {
            trips.addAll(snapshot.trips());
        }
        return trips;
    }

    /** Where every train in the newest snapshots is. Unlike the saved positions, trains no feed lists now are left out. */
    public List<LivePosition> allLivePositions() {
        List<LivePosition> positions = new ArrayList<>();
        for (LiveFeedSnapshot snapshot : latestSnapshots.values()) {
            positions.addAll(snapshot.positions());
        }
        return positions;
    }

    public void refreshAllFeeds() {
        if (Thread.currentThread().isInterrupted()) {
            return;
        }
        long deadline = System.nanoTime() + requestTimeout.toNanos();
        Map<LiveFeed, CompletableFuture<HttpResponse<byte[]>>> downloads = new EnumMap<>(LiveFeed.class);
        for (LiveFeed feed : LiveFeed.values()) {
            downloads.put(feed, download(feed));
        }
        if (!waitForDownloads(downloads, deadline)) {
            return;
        }
        List<LivePosition> newPositions = new ArrayList<>();
        for (LiveFeed feed : LiveFeed.values()) {
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            newPositions.addAll(refreshFeed(feed, downloads.get(feed)));
        }
        if (Thread.currentThread().isInterrupted()) {
            return;
        }
        Instant cutoff = Instant.now().minus(FORGET_AFTER);
        forgetSnapshotsOlderThan(cutoff);
        savePositions(newPositions, cutoff);
        printSummary();
    }

    private boolean waitForDownloads(Map<LiveFeed, CompletableFuture<HttpResponse<byte[]>>> downloads, long deadline) {
        try {
            for (CompletableFuture<HttpResponse<byte[]>> download : downloads.values()) {
                try {
                    long remainingNanos = Math.max(0, deadline - System.nanoTime());
                    download.get(remainingNanos, TimeUnit.NANOSECONDS);
                } catch (ExecutionException | CancellationException e) {
                    // Report each failure with its feed when processing the results below.
                }
            }
            return true;
        } catch (TimeoutException e) {
            cancelDownloads(downloads);
            return true;
        } catch (InterruptedException e) {
            cancelDownloads(downloads);
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void cancelDownloads(Map<LiveFeed, CompletableFuture<HttpResponse<byte[]>>> downloads) {
        for (CompletableFuture<HttpResponse<byte[]>> download : downloads.values()) {
            download.cancel(true);
        }
    }

    // This runs on a timer. An exception that escaped would silently cancel every future run, so nothing escapes.
    private List<LivePosition> refreshFeed(LiveFeed feed, CompletableFuture<HttpResponse<byte[]>> download) {
        try {
            HttpResponse<byte[]> response = download.get();
            if (response.statusCode() != 200) {
                throw new IOException("HTTP status " + response.statusCode());
            }
            LiveFeedSnapshot snapshot = LiveFeedParser.parse(feed, response.body());
            if (keepIfNewer(snapshot)) {
                return snapshot.positions();
            }
        } catch (CancellationException e) {
            System.err.println("Live feed " + feed + " failed, keeping the previous snapshot: feed timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            System.err.println("Live feed " + feed + " failed, keeping the previous snapshot: " + e.getMessage());
        }
        return List.of();
    }

    /** MTA can answer with an older copy than the one before. The newest is always the one to keep. */
    boolean keepIfNewer(LiveFeedSnapshot snapshot) {
        Instant now = Instant.now();
        if (snapshot.feedTimestamp().isAfter(now.plus(MAX_CLOCK_DIFFERENCE))) {
            System.err.println("Live feed " + snapshot.feed() + " has a future timestamp: " + snapshot.feedTimestamp()
                    + ". Ignored its snapshot.");
            return false;
        }
        if (snapshot.feedTimestamp().isBefore(now.minus(FORGET_AFTER))) {
            System.err.println("Live feed " + snapshot.feed() + " is stale: timestamp " + snapshot.feedTimestamp()
                    + ". Ignored its old snapshot.");
            return false;
        }
        LiveFeedSnapshot current = latestSnapshots.get(snapshot.feed());
        if (current != null && !snapshot.feedTimestamp().isAfter(current.feedTimestamp())) {
            return false;
        }
        latestSnapshots.put(snapshot.feed(), snapshot);
        return true;
    }

    /**
     * Saves the new positions and deletes the ones no feed has listed since the cutoff. A database problem
     * shouldn't lose the snapshots already in memory, so it's caught here and logged as one line per refresh.
     */
    void savePositions(List<LivePosition> newPositions, Instant cutoff) {
        try {
            positionStore.save(newPositions);
            positionStore.deleteNotSeenSince(cutoff);
        } catch (Exception e) {
            System.err.println("Saving train positions failed, live times still work: " + e.getMessage());
        }
    }

    void forgetSnapshotsOlderThan(Instant cutoff) {
        for (LiveFeed feed : LiveFeed.values()) {
            LiveFeedSnapshot snapshot = latestSnapshots.get(feed);
            if (snapshot != null && snapshot.feedTimestamp().isBefore(cutoff)) {
                latestSnapshots.remove(feed);
                System.err.println("Live feed " + feed + " snapshot is over " + FORGET_AFTER.toMinutes()
                        + " minutes old. Dropped its stale snapshot.");
            }
        }
    }

    private CompletableFuture<HttpResponse<byte[]>> download(LiveFeed feed) {
        try {
            HttpRequest request = HttpRequest.newBuilder(feed.url())
                    .timeout(requestTimeout)
                    .GET()
                    .build();
            return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (Exception e) {
            return CompletableFuture.failedFuture(e);
        }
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
