package io.github.ajetli.subway.realtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.protobuf.InvalidProtocolBufferException;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** Uses real G and L feeds saved from MTA on 2026-11-23. */
class LiveFeedParserTest {

    @Test
    void readsEveryTripInTheGFeed() throws Exception {
        LiveFeedSnapshot snapshot = LiveFeedParser.parse(LiveFeed.G, readFixture("gtfs-g.pb"));

        assertEquals(Instant.ofEpochSecond(1795451894), snapshot.feedTimestamp());
        assertEquals(24, snapshot.trips().size());
        for (LiveTrip trip : snapshot.trips()) {
            assertEquals("G", trip.routeId());
        }
    }

    @Test
    void readsTripIdStartDateAndUpcomingStops() throws Exception {
        LiveFeedSnapshot snapshot = LiveFeedParser.parse(LiveFeed.G, readFixture("gtfs-g.pb"));
        LiveTrip firstTrip = snapshot.trips().get(0);

        assertEquals("066400_G..N14R", firstTrip.tripId());
        assertEquals(LocalDate.of(2026, 11, 23), firstTrip.startDate());
        assertEquals("G24N", firstTrip.upcomingStops().get(0).stopId());
    }

    @Test
    void leavesMissingTimesEmptyInsteadOfMakingThemUp() throws Exception {
        LiveFeedSnapshot snapshot = LiveFeedParser.parse(LiveFeed.L, readFixture("gtfs-l.pb"));

        int stopsWithoutDeparture = 0;
        for (LiveTrip trip : snapshot.trips()) {
            for (LiveStopTime stop : trip.upcomingStops()) {
                if (stop.departureTime() == null) {
                    stopsWithoutDeparture++;
                }
            }
        }
        assertEquals(32, stopsWithoutDeparture);
    }

    @Test
    void rejectsBytesThatAreNotAFeed() {
        byte[] garbage = {1, 2, 3, 4, 5};

        assertThrows(InvalidProtocolBufferException.class, () -> LiveFeedParser.parse(LiveFeed.G, garbage));
    }

    private byte[] readFixture(String fileName) throws IOException {
        try (InputStream input = getClass().getResourceAsStream("/realtime/" + fileName)) {
            return input.readAllBytes();
        }
    }
}
