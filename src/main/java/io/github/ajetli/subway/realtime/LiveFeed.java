package io.github.ajetli.subway.realtime;

import java.net.URI;

/** MTA splits live subway data into one feed per group of lines. */
public enum LiveFeed {
    ACE("gtfs-ace"),
    BDFM("gtfs-bdfm"),
    G("gtfs-g"),
    JZ("gtfs-jz"),
    NQRW("gtfs-nqrw"),
    L("gtfs-l"),
    // Covers the 1 through 7 lines and the 42 St shuttle (GS).
    NUMBERED_LINES("gtfs"),
    STATEN_ISLAND_RAILWAY("gtfs-si");

    private static final String BASE_URL = "https://api-endpoint.mta.info/Dataservice/mtagtfsfeeds/nyct%2F";

    private final String feedName;

    LiveFeed(String feedName) {
        this.feedName = feedName;
    }

    public URI url() {
        return URI.create(BASE_URL + feedName);
    }
}
