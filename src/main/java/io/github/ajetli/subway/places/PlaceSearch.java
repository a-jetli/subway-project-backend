package io.github.ajetli.subway.places;

import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Turns typed place text into coordinates by checking Postgres first and falling back to Nominatim
 * under a shared 1-request-per-second rate limit.
 */
public class PlaceSearch {

    private static final Duration MIN_REQUEST_GAP = Duration.ofSeconds(1);
    private static final Duration MAX_WAIT = Duration.ofSeconds(2);
    private static final String TURNED_OFF_MESSAGE = "Place search is turned off.";
    private static final String BUSY_MESSAGE = "Place search is busy. Try again in a moment.";
    private static final String FAILED_MESSAGE = "Place search isn't working right now.";

    private final NominatimClient nominatim;
    private final PlaceCache cache;
    // Nominatim allows at most 1 request per second across the whole app. One fair lock serializes
    // every request thread and enforces a 1-second gap after each call, giving up past 2 seconds.
    private final ReentrantLock rateLimitLock = new ReentrantLock(true);
    private long lastCallFinishedNanos;
    private boolean hasCalledNominatim;

    public PlaceSearch(NominatimClient nominatim, PlaceCache cache) {
        this.nominatim = nominatim;
        this.cache = cache;
    }

    public static String normalize(String text) {
        return text.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    public List<Place> search(String text) throws PlaceSearchUnavailableException, InterruptedException {
        String queryKey = normalize(text);
        Optional<List<Place>> cached = findInCache(queryKey);
        if (cached.isPresent()) {
            return cached.get();
        }
        if (nominatim == null) {
            throw new PlaceSearchUnavailableException(TURNED_OFF_MESSAGE);
        }
        List<Place> places = searchNominatim(queryKey);
        saveInCache(queryKey, places);
        return places;
    }

    private Optional<List<Place>> findInCache(String queryKey) {
        try {
            return cache.find(queryKey, Instant.now());
        } catch (SQLException e) {
            System.err.println("Reading place search cache failed, continuing without cache: " + e.getMessage());
            return Optional.empty();
        }
    }

    private void saveInCache(String queryKey, List<Place> places) {
        try {
            cache.save(queryKey, places, Instant.now());
        } catch (SQLException e) {
            System.err.println("Saving place search cache failed: " + e.getMessage());
        }
    }

    private List<Place> searchNominatim(String queryKey)
            throws PlaceSearchUnavailableException, InterruptedException {
        long deadlineNanos = System.nanoTime() + MAX_WAIT.toNanos();
        if (!rateLimitLock.tryLock(MAX_WAIT.toNanos(), TimeUnit.NANOSECONDS)) {
            throw new PlaceSearchUnavailableException(BUSY_MESSAGE);
        }
        try {
            waitForNextSlot(deadlineNanos);
            return callNominatim(queryKey);
        } finally {
            rateLimitLock.unlock();
        }
    }

    private void waitForNextSlot(long deadlineNanos)
            throws PlaceSearchUnavailableException, InterruptedException {
        if (!hasCalledNominatim) {
            return;
        }
        long nextAllowedNanos = lastCallFinishedNanos + MIN_REQUEST_GAP.toNanos();
        if (nextAllowedNanos - deadlineNanos > 0) {
            throw new PlaceSearchUnavailableException(BUSY_MESSAGE);
        }
        long remainingNanos = nextAllowedNanos - System.nanoTime();
        while (remainingNanos > 0) {
            TimeUnit.NANOSECONDS.sleep(remainingNanos);
            remainingNanos = nextAllowedNanos - System.nanoTime();
        }
    }

    private List<Place> callNominatim(String queryKey)
            throws PlaceSearchUnavailableException, InterruptedException {
        try {
            return nominatim.search(queryKey);
        } catch (IOException e) {
            throw new PlaceSearchUnavailableException(FAILED_MESSAGE, e);
        } finally {
            lastCallFinishedNanos = System.nanoTime();
            hasCalledNominatim = true;
        }
    }
}
