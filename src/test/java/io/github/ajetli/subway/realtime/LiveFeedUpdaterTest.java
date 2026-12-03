package io.github.ajetli.subway.realtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.google.transit.realtime.GtfsRealtime.FeedEntity;
import com.google.transit.realtime.GtfsRealtime.FeedHeader;
import com.google.transit.realtime.GtfsRealtime.FeedMessage;
import com.google.transit.realtime.GtfsRealtime.TripDescriptor;
import com.google.transit.realtime.GtfsRealtime.VehiclePosition;
import com.sun.net.httpserver.HttpServer;
import io.github.ajetli.subway.DatabaseConfig;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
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
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import org.junit.jupiter.api.Test;

class LiveFeedUpdaterTest {

    @Test
    void stalledBodiesDoNotBlockHealthyFeedsOrTheNextRefresh() throws Exception {
        try (FakeFeedServer server = new FakeFeedServer(0);
             HttpClient delegate = HttpClient.newHttpClient()) {
            server.stalledFeeds.add(LiveFeed.ACE);
            server.stalledFeeds.add(LiveFeed.BDFM);
            LocalHttpClient client = new LocalHttpClient(delegate, server.url());
            RecordingPositionStore positions = new RecordingPositionStore();
            LiveFeedUpdater updater = new LiveFeedUpdater(client, positions, Duration.ofMillis(500));
            LiveFeedSnapshot previous = new LiveFeedSnapshot(LiveFeed.ACE, server.timestamp.minusSeconds(30),
                    List.of(), List.of());
            assertTrue(updater.keepIfNewer(previous));

            assertTimeoutPreemptively(Duration.ofSeconds(2), updater::refreshAllFeeds);

            assertEquals(LiveFeed.values().length, server.requests.get());
            assertSame(previous, updater.latestSnapshot(LiveFeed.ACE).orElseThrow());
            assertTrue(updater.latestSnapshot(LiveFeed.BDFM).isEmpty());
            assertEquals(LiveFeed.values().length - 2, positions.saved.size());
            server.stalledFeeds.clear();
            server.releaseBodies.countDown();
            assertTimeoutPreemptively(Duration.ofSeconds(2), updater::refreshAllFeeds);
            assertEquals(LiveFeed.values().length, updater.latestSnapshots().size());
            assertEquals(2, positions.saved.size());
        }
    }

    @Test
    void allUnfinishedDownloadsShareOneDeadlineAndAreCancelled() {
        List<CompletableFuture<?>> downloads = new ArrayList<>();
        HttpClient client = new TestHttpClient() {
            @Override
            public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                    HttpRequest request, HttpResponse.BodyHandler<T> handler) {
                CompletableFuture<HttpResponse<T>> download = new CompletableFuture<>();
                downloads.add(download);
                return download;
            }
        };
        RecordingPositionStore positions = new RecordingPositionStore();
        LiveFeedUpdater updater = new LiveFeedUpdater(client, positions, Duration.ofMillis(250));

        assertTimeoutPreemptively(Duration.ofSeconds(1), updater::refreshAllFeeds);

        assertEquals(LiveFeed.values().length, downloads.size());
        for (CompletableFuture<?> download : downloads) {
            assertTrue(download.isCancelled());
        }
        assertTrue(updater.latestSnapshots().isEmpty());
        assertTrue(positions.cleanedUp);
    }

    @Test
    void futureSnapshotsAreLoggedAndCannotFreezeTheFeed() {
        LiveFeedUpdater updater = new LiveFeedUpdater(HttpClient.newHttpClient(), null);
        Instant now = Instant.now();
        LiveFeedSnapshot future = new LiveFeedSnapshot(LiveFeed.G, now.plusSeconds(120), List.of(), List.of());
        LiveFeedSnapshot current = new LiveFeedSnapshot(LiveFeed.G, now, List.of(), List.of());
        PrintStream realError = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured));
        try {
            assertFalse(updater.keepIfNewer(future));
            assertTrue(updater.keepIfNewer(current));
            assertFalse(updater.keepIfNewer(future));
            assertSame(current, updater.latestSnapshot(LiveFeed.G).orElseThrow());
        } finally {
            System.setErr(realError);
        }
        assertEquals(2, captured.toString().lines().count());
        assertTrue(captured.toString().contains("future"));
    }

    @Test
    void allowsSmallDifferencesBetweenFeedAndLocalClocks() {
        LiveFeedUpdater updater = new LiveFeedUpdater(HttpClient.newHttpClient(), null);
        LiveFeedSnapshot snapshot = new LiveFeedSnapshot(LiveFeed.G, Instant.now().plusSeconds(30), List.of(), List.of());

        assertTrue(updater.keepIfNewer(snapshot));
    }

    @Test
    void downloadsSlowFeedsTogether() throws Exception {
        try (FakeFeedServer server = new FakeFeedServer(1000);
             HttpClient client = HttpClient.newHttpClient()) {
            RecordingPositionStore positions = new RecordingPositionStore();
            LiveFeedUpdater updater = new LiveFeedUpdater(new LocalHttpClient(client, server.url()), positions);

            long started = System.nanoTime();
            updater.refreshAllFeeds();
            long elapsedMillis = Duration.ofNanos(System.nanoTime() - started).toMillis();

            assertEquals(LiveFeed.values().length, server.requests.get());
            assertEquals(LiveFeed.values().length, updater.latestSnapshots().size());
            assertEquals(LiveFeed.values().length, positions.saved.size());
            for (int index = 0; index < LiveFeed.values().length; index++) {
                LiveFeed feed = LiveFeed.values()[index];
                assertEquals(server.timestamp, updater.latestSnapshot(feed).orElseThrow().feedTimestamp());
                assertEquals(feed.name(), positions.saved.get(index).tripId());
            }
            assertSame(Thread.currentThread(), positions.savingThread);
            assertTrue(positions.cleanedUp);
            System.out.println("Two 1000 ms feeds refreshed in " + elapsedMillis + " ms");
            assertTrue(elapsedMillis < 1800, "Refresh took " + elapsedMillis + " ms; slow downloads should overlap");
        }
    }

    @Test
    void failedFeedsKeepTheirSnapshotsAndHealthyFeedsStillUpdateInFeedOrder() throws Exception {
        try (FakeFeedServer server = new FakeFeedServer(0);
             HttpClient delegate = HttpClient.newHttpClient()) {
            server.statuses.put(LiveFeed.ACE, 503);
            server.bodies.put(LiveFeed.BDFM, new byte[] {1, 2, 3});
            HttpClient client = new LocalHttpClient(delegate, server.url()) {
                @Override
                public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                        HttpRequest request, HttpResponse.BodyHandler<T> handler) {
                    if (request.uri().equals(LiveFeed.G.url())) {
                        return CompletableFuture.failedFuture(new IOException("connection failed"));
                    }
                    if (request.uri().equals(LiveFeed.JZ.url())) {
                        throw new IllegalStateException("cannot start download");
                    }
                    if (request.uri().equals(LiveFeed.NQRW.url())) {
                        CompletableFuture<HttpResponse<T>> cancelled = new CompletableFuture<>();
                        cancelled.cancel(true);
                        return cancelled;
                    }
                    return super.sendAsync(request, handler);
                }
            };
            RecordingPositionStore positions = new RecordingPositionStore();
            LiveFeedUpdater updater = new LiveFeedUpdater(client, positions);
            Map<LiveFeed, LiveFeedSnapshot> previous = new EnumMap<>(LiveFeed.class);
            for (LiveFeed feed : LiveFeed.values()) {
                Instant timestamp = server.timestamp.minusSeconds(30);
                if (feed == LiveFeed.L) {
                    timestamp = server.timestamp.plusSeconds(1);
                }
                LiveFeedSnapshot snapshot = new LiveFeedSnapshot(feed, timestamp, List.of(), List.of());
                previous.put(feed, snapshot);
                assertTrue(updater.keepIfNewer(snapshot));
            }
            PrintStream realError = System.err;
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            System.setErr(new PrintStream(captured));
            try {
                updater.refreshAllFeeds();
            } finally {
                System.setErr(realError);
            }

            List<String> errors = captured.toString().lines().toList();
            assertEquals(5, errors.size());
            for (int index = 0; index < 5; index++) {
                LiveFeed feed = LiveFeed.values()[index];
                assertTrue(errors.get(index).startsWith("Live feed " + feed + " failed, keeping the previous snapshot:"));
                assertSame(previous.get(feed), updater.latestSnapshot(feed).orElseThrow());
            }
            assertTrue(errors.get(0).contains("HTTP status 503"));
            assertTrue(errors.get(2).contains("connection failed"));
            assertTrue(errors.get(3).contains("cannot start download"));
            assertSame(previous.get(LiveFeed.L), updater.latestSnapshot(LiveFeed.L).orElseThrow());
            assertEquals(server.timestamp, updater.latestSnapshot(LiveFeed.NUMBERED_LINES).orElseThrow().feedTimestamp());
            assertEquals(server.timestamp, updater.latestSnapshot(LiveFeed.STATEN_ISLAND_RAILWAY).orElseThrow().feedTimestamp());
            assertEquals(2, positions.saved.size());
            assertEquals(LiveFeed.NUMBERED_LINES.name(), positions.saved.get(0).tripId());
            assertEquals(LiveFeed.STATEN_ISLAND_RAILWAY.name(), positions.saved.get(1).tripId());
            assertSame(Thread.currentThread(), positions.savingThread);
            assertTrue(positions.cleanedUp);
        }
    }

    @Test
    void anOlderCopyOfAFeedNeverReplacesANewerOne() {
        LiveFeedUpdater updater = new LiveFeedUpdater(HttpClient.newHttpClient(), null);
        Instant now = Instant.now();
        LiveFeedSnapshot newer = new LiveFeedSnapshot(LiveFeed.G, now, List.of(), List.of());
        LiveFeedSnapshot older = new LiveFeedSnapshot(LiveFeed.G, now.minusSeconds(30), List.of(), List.of());

        assertTrue(updater.keepIfNewer(newer));
        assertFalse(updater.keepIfNewer(older));

        assertEquals(now, updater.latestSnapshot(LiveFeed.G).orElseThrow().feedTimestamp());
    }

    @Test
    void anEqualTimestampNeverReplacesTheCurrentSnapshot() {
        LiveFeedUpdater updater = new LiveFeedUpdater(HttpClient.newHttpClient(), null);
        Instant now = Instant.now();
        LiveFeedSnapshot first = new LiveFeedSnapshot(LiveFeed.G, now, List.of(), List.of());
        LiveFeedSnapshot repeated = new LiveFeedSnapshot(LiveFeed.G, now, List.of(), List.of());

        assertTrue(updater.keepIfNewer(first));
        assertFalse(updater.keepIfNewer(repeated));
        assertSame(first, updater.latestSnapshot(LiveFeed.G).orElseThrow());
    }

    @Test
    void staleAndMissingTimestampsAreNeverStoredEvenOnRepeatedDownloads() {
        LiveFeedUpdater updater = new LiveFeedUpdater(HttpClient.newHttpClient(), null);
        PrintStream realError = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured));
        try {
            for (Instant timestamp : List.of(Instant.now().minusSeconds(601), Instant.EPOCH)) {
                LiveFeedSnapshot snapshot = new LiveFeedSnapshot(LiveFeed.G, timestamp, List.of(), List.of());

                assertFalse(updater.keepIfNewer(snapshot));
                assertFalse(updater.keepIfNewer(snapshot));
                assertTrue(updater.latestSnapshot(LiveFeed.G).isEmpty());
            }
        } finally {
            System.setErr(realError);
        }

        assertTrue(captured.toString().contains("stale"));
        assertFalse(captured.toString().contains("failed"));
    }

    @Test
    void anExpiredSnapshotIsReportedAsStaleRatherThanFailed() {
        LiveFeedUpdater updater = new LiveFeedUpdater(HttpClient.newHttpClient(), null);
        Instant now = Instant.now();
        LiveFeedSnapshot snapshot = new LiveFeedSnapshot(LiveFeed.G, now, List.of(), List.of());
        assertTrue(updater.keepIfNewer(snapshot));
        PrintStream realError = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured));
        try {
            updater.forgetSnapshotsOlderThan(now.plusSeconds(601));
            updater.forgetSnapshotsOlderThan(now.plusSeconds(616));
        } finally {
            System.setErr(realError);
        }

        assertTrue(updater.latestSnapshot(LiveFeed.G).isEmpty());
        assertEquals(1, captured.toString().lines().count());
        assertTrue(captured.toString().contains("stale"));
        assertFalse(captured.toString().contains("failed"));
    }

    @Test
    void anUnreachableDatabaseLogsOneLinePerRefresh() {
        // Nothing listens on port 1, so every connection is refused.
        DatabaseConfig nowhere = new DatabaseConfig("jdbc:postgresql://localhost:1/none", "user", "secret");
        LiveFeedUpdater updater = new LiveFeedUpdater(HttpClient.newHttpClient(), new LivePositionStore(nowhere));
        PrintStream realError = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured));
        try {
            updater.savePositions(List.of(), Instant.now());
        } finally {
            System.setErr(realError);
        }

        assertEquals(1, captured.toString().lines().count());
    }

    @Test
    void interruptionWhileWaitingCancelsDownloadsAndStopsTheRefresh() throws Exception {
        List<CompletableFuture<?>> downloads = new ArrayList<>();
        CountDownLatch requestsStarted = new CountDownLatch(LiveFeed.values().length);
        HttpClient client = new TestHttpClient() {
            @Override
            public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                    HttpRequest request, HttpResponse.BodyHandler<T> handler) {
                CompletableFuture<HttpResponse<T>> download = new CompletableFuture<>();
                downloads.add(download);
                requestsStarted.countDown();
                return download;
            }
        };
        RecordingPositionStore positions = new RecordingPositionStore();
        LiveFeedUpdater updater = new LiveFeedUpdater(client, positions);
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread refreshThread = new Thread(() -> {
            updater.refreshAllFeeds();
            interrupted.set(Thread.currentThread().isInterrupted());
        });
        refreshThread.start();
        try {
            assertTrue(requestsStarted.await(2, TimeUnit.SECONDS));
            refreshThread.interrupt();
            refreshThread.join(2000);
            assertFalse(refreshThread.isAlive());
            assertTrue(interrupted.get());
            for (CompletableFuture<?> download : downloads) {
                assertTrue(download.isCancelled());
            }
            assertTrue(updater.latestSnapshots().isEmpty());
            assertNull(positions.savingThread);
            assertFalse(positions.cleanedUp);
        } finally {
            refreshThread.interrupt();
            refreshThread.join(2000);
        }
    }

    @Test
    void anAlreadyInterruptedThreadDoesNotStartAnyDownloads() {
        AtomicInteger requests = new AtomicInteger();
        HttpClient client = new TestHttpClient() {
            @Override
            public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                    HttpRequest request, HttpResponse.BodyHandler<T> handler) {
                requests.incrementAndGet();
                return new CompletableFuture<>();
            }
        };
        LiveFeedUpdater updater = new LiveFeedUpdater(client, null);
        Thread.currentThread().interrupt();
        try {
            updater.refreshAllFeeds();
            assertEquals(0, requests.get());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            // Clear the interrupt flag so it does not leak into other tests on this thread.
            Thread.interrupted();
        }
    }

    private static class RecordingPositionStore extends LivePositionStore {

        private List<LivePosition> saved = List.of();
        private Thread savingThread;
        private boolean cleanedUp;

        RecordingPositionStore() {
            super(null);
        }

        @Override
        public void save(List<LivePosition> positions) {
            saved = List.copyOf(positions);
            savingThread = Thread.currentThread();
        }

        @Override
        public int deleteNotSeenSince(Instant cutoff) {
            assertSame(savingThread, Thread.currentThread());
            cleanedUp = true;
            return 0;
        }
    }

    private static class FakeFeedServer implements AutoCloseable {

        private final HttpServer server;
        private final ExecutorService executor = Executors.newFixedThreadPool(LiveFeed.values().length);
        private final AtomicInteger requests = new AtomicInteger();
        private final Instant timestamp = Instant.ofEpochSecond(Instant.now().getEpochSecond());
        private final Map<LiveFeed, Integer> statuses = new EnumMap<>(LiveFeed.class);
        private final Map<LiveFeed, byte[]> bodies = new EnumMap<>(LiveFeed.class);
        private final Set<LiveFeed> stalledFeeds = ConcurrentHashMap.newKeySet();
        private final CountDownLatch releaseBodies = new CountDownLatch(1);

        FakeFeedServer(long delayMillis) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
            server.createContext("/", exchange -> {
                try (exchange) {
                    requests.incrementAndGet();
                    LiveFeed feed = LiveFeed.valueOf(exchange.getRequestURI().getPath().substring(1));
                    if (feed == LiveFeed.ACE || feed == LiveFeed.BDFM) {
                        try {
                            Thread.sleep(delayMillis);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                    byte[] body = bodies.getOrDefault(feed, feedBytes(feed, timestamp));
                    exchange.sendResponseHeaders(statuses.getOrDefault(feed, 200), body.length);
                    if (stalledFeeds.contains(feed)) {
                        exchange.getResponseBody().write(body[0]);
                        exchange.getResponseBody().flush();
                        try {
                            releaseBodies.await();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return;
                    }
                    exchange.getResponseBody().write(body);
                }
            });
            server.start();
        }

        URI url() {
            return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        }

        @Override
        public void close() {
            releaseBodies.countDown();
            server.stop(0);
            executor.shutdownNow();
            executor.close();
        }
    }

    private static byte[] feedBytes(LiveFeed feed, Instant timestamp) {
        TripDescriptor trip = TripDescriptor.newBuilder()
                .setTripId(feed.name()).setRouteId("G").setStartDate("20261202").build();
        VehiclePosition position = VehiclePosition.newBuilder().setTrip(trip)
                .setStopId("G24N").setTimestamp(timestamp.getEpochSecond()).build();
        return FeedMessage.newBuilder()
                .setHeader(FeedHeader.newBuilder().setGtfsRealtimeVersion("1.0")
                        .setTimestamp(timestamp.getEpochSecond()))
                .addEntity(FeedEntity.newBuilder().setId(feed.name()).setVehicle(position))
                .build().toByteArray();
    }

    private static class LocalHttpClient extends TestHttpClient {

        private final HttpClient delegate;
        private final URI serverUrl;

        LocalHttpClient(HttpClient delegate, URI serverUrl) {
            this.delegate = delegate;
            this.serverUrl = serverUrl;
        }

        private HttpRequest localRequest(HttpRequest request) {
            for (LiveFeed feed : LiveFeed.values()) {
                if (feed.url().equals(request.uri())) {
                    return HttpRequest.newBuilder(serverUrl.resolve("/" + feed.name()))
                            .timeout(request.timeout().orElseThrow()).GET().build();
                }
            }
            throw new AssertionError("Unknown feed: " + request.uri());
        }

        @Override
        public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler)
                throws IOException, InterruptedException {
            return delegate.send(localRequest(request), responseBodyHandler);
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) {
            return delegate.sendAsync(localRequest(request), responseBodyHandler);
        }
    }

    private abstract static class TestHttpClient extends HttpClient {

        @Override
        public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler)
                throws IOException, InterruptedException {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<CookieHandler> cookieHandler() {
            return Optional.empty();
        }

        @Override
        public Optional<Duration> connectTimeout() {
            return Optional.empty();
        }

        @Override
        public Redirect followRedirects() {
            return Redirect.NEVER;
        }

        @Override
        public Optional<ProxySelector> proxy() {
            return Optional.empty();
        }

        @Override
        public SSLContext sslContext() {
            return null;
        }

        @Override
        public SSLParameters sslParameters() {
            return new SSLParameters();
        }

        @Override
        public Optional<Authenticator> authenticator() {
            return Optional.empty();
        }

        @Override
        public Version version() {
            return Version.HTTP_1_1;
        }

        @Override
        public Optional<Executor> executor() {
            return Optional.empty();
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                HttpRequest request,
                HttpResponse.BodyHandler<T> responseBodyHandler,
                HttpResponse.PushPromiseHandler<T> pushPromiseHandler) {
            throw new UnsupportedOperationException();
        }
    }
}
