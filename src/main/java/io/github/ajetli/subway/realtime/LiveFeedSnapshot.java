package io.github.ajetli.subway.realtime;

import java.time.Instant;
import java.util.List;

/** One parsed download of one live feed. feedTimestamp is when MTA built it, not when we fetched it. */
public record LiveFeedSnapshot(LiveFeed feed, Instant feedTimestamp, List<LiveTrip> trips) {
}
