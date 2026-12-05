package io.github.ajetli.subway.realtime;

import java.time.Instant;
import java.util.List;

/**
 * One parsed download of one live feed. feedTimestamp is when MTA built it, not when we fetched it.
 * trips holds each train's predicted times. positions holds where each train was last seen.
 */
public record LiveFeedSnapshot(LiveFeed feed, Instant feedTimestamp, List<LiveTrip> trips, List<LivePosition> positions) {

    public LiveFeedSnapshot {
        trips = List.copyOf(trips);
        positions = List.copyOf(positions);
    }
}
