package io.github.ajetli.subway.realtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.transit.realtime.GtfsRealtime.FeedEntity;
import com.google.transit.realtime.GtfsRealtime.FeedHeader;
import com.google.transit.realtime.GtfsRealtime.FeedMessage;
import com.google.transit.realtime.GtfsRealtime.TripDescriptor;
import com.google.transit.realtime.GtfsRealtime.TripUpdate;
import com.google.transit.realtime.GtfsRealtime.TripUpdate.StopTimeEvent;
import com.google.transit.realtime.GtfsRealtime.TripUpdate.StopTimeUpdate;
import com.google.transit.realtime.GtfsRealtime.VehiclePosition;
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
    void readsWhetherMtaHasGivenEachTripARealTrain() throws Exception {
        LiveFeedSnapshot snapshot = LiveFeedParser.parse(LiveFeed.G, readFixture("gtfs-g.pb"));
        int unassignedCount = 0;
        for (LiveTrip trip : snapshot.trips()) {
            if (!trip.assigned()) {
                unassignedCount++;
            }
        }

        assertEquals(14, unassignedCount);
        assertTrue(snapshot.trips().get(0).assigned());
    }

    @Test
    void readsWhereEachTrainWasLastSeen() throws Exception {
        LiveFeedSnapshot snapshot = LiveFeedParser.parse(LiveFeed.G, readFixture("gtfs-g.pb"));
        LivePosition firstPosition = snapshot.positions().get(0);

        assertEquals(24, snapshot.positions().size());
        assertEquals("066400_G..N14R", firstPosition.tripId());
        assertEquals("G24N", firstPosition.stopId());
        assertEquals(TrainStatus.STOPPED_AT, firstPosition.status());
        assertEquals(Instant.parse("2026-11-23T16:38:07Z"), firstPosition.positionTime());
        assertEquals(snapshot.feedTimestamp(), firstPosition.seenInFeedAt());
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

    @Test
    void oneBrokenTripDoesNotLoseTheWholeFeed() throws Exception {
        FeedMessage original = FeedMessage.parseFrom(readFixture("gtfs-g.pb"));
        FeedEntity noStartDate = FeedEntity.newBuilder().setId("broken")
                .setTripUpdate(TripUpdate.newBuilder().setTrip(TripDescriptor.newBuilder().setTripId("x")))
                .build();
        byte[] withBrokenTrip = original.toBuilder().addEntity(noStartDate).build().toByteArray();

        assertEquals(24, LiveFeedParser.parse(LiveFeed.G, withBrokenTrip).trips().size());
    }

    @Test
    void impossibleTripStartDatesDoNotLoseTheRestOfTheFeed() throws Exception {
        FeedMessage original = FeedMessage.parseFrom(readFixture("gtfs-g.pb"));
        for (String startDate : new String[] {"20261301", "00000000", "20260229"}) {
            TripDescriptor trip = TripDescriptor.newBuilder().setTripId("broken").setStartDate(startDate).build();
            FeedEntity broken = FeedEntity.newBuilder().setId("broken")
                    .setTripUpdate(TripUpdate.newBuilder().setTrip(trip)).build();
            byte[] bytes = original.toBuilder().addEntity(broken).build().toByteArray();

            LiveFeedSnapshot snapshot = LiveFeedParser.parse(LiveFeed.G, bytes);

            assertEquals(24, snapshot.trips().size(), startDate);
            assertEquals(24, snapshot.positions().size(), startDate);
        }
    }

    @Test
    void impossibleVehicleStartDatesDoNotLoseTheRestOfTheFeed() throws Exception {
        FeedMessage original = FeedMessage.parseFrom(readFixture("gtfs-g.pb"));
        for (String startDate : new String[] {"20261301", "00000000", "20260229"}) {
            TripDescriptor trip = TripDescriptor.newBuilder().setTripId("broken").setStartDate(startDate).build();
            VehiclePosition vehicle = VehiclePosition.newBuilder().setTrip(trip)
                    .setStopId("G24N").setTimestamp(1795451894).build();
            FeedEntity broken = FeedEntity.newBuilder().setId("broken").setVehicle(vehicle).build();
            byte[] bytes = original.toBuilder().addEntity(broken).build().toByteArray();

            LiveFeedSnapshot snapshot = LiveFeedParser.parse(LiveFeed.G, bytes);

            assertEquals(24, snapshot.trips().size(), startDate);
            assertEquals(24, snapshot.positions().size(), startDate);
        }
    }

    @Test
    void statenIslandExpressTrainsUseTheSchedulesLineName() throws Exception {
        TripDescriptor trip = TripDescriptor.newBuilder()
                .setTripId("037500_SI.N28R").setRouteId("SS").setStartDate("20261130").build();
        VehiclePosition vehicle = VehiclePosition.newBuilder().setTrip(trip).setStopId("S14N").setTimestamp(1796037600).build();
        FeedMessage message = FeedMessage.newBuilder()
                .setHeader(FeedHeader.newBuilder().setGtfsRealtimeVersion("1.0").setTimestamp(1796037600))
                .addEntity(FeedEntity.newBuilder().setId("1").setTripUpdate(TripUpdate.newBuilder().setTrip(trip)))
                .addEntity(FeedEntity.newBuilder().setId("2").setVehicle(vehicle)).build();

        LiveFeedSnapshot snapshot = LiveFeedParser.parse(LiveFeed.STATEN_ISLAND_RAILWAY, message.toByteArray());

        assertEquals("SI", snapshot.trips().get(0).routeId());
        assertEquals("SI", snapshot.positions().get(0).routeId());
    }

    @Test
    void anArrivalWithNoTimeIsMissingNotNineteenSeventy() throws Exception {
        TripUpdate update = TripUpdate.newBuilder()
                .setTrip(TripDescriptor.newBuilder().setTripId("066400_G..N14R").setStartDate("20261123"))
                .addStopTimeUpdate(StopTimeUpdate.newBuilder().setStopId("G24N").setArrival(StopTimeEvent.newBuilder().setDelay(30)))
                .build();
        FeedMessage message = FeedMessage.newBuilder()
                .setHeader(FeedHeader.newBuilder().setGtfsRealtimeVersion("1.0").setTimestamp(1795451894))
                .addEntity(FeedEntity.newBuilder().setId("1").setTripUpdate(update)).build();

        LiveTrip trip = LiveFeedParser.parse(LiveFeed.G, message.toByteArray()).trips().get(0);

        assertEquals(null, trip.upcomingStops().get(0).arrivalTime());
    }

    private byte[] readFixture(String fileName) throws IOException {
        try (InputStream input = getClass().getResourceAsStream("/realtime/" + fileName)) {
            return input.readAllBytes();
        }
    }
}
