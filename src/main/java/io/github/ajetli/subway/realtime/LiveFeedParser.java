package io.github.ajetli.subway.realtime;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.transit.realtime.GtfsRealtime.FeedEntity;
import com.google.transit.realtime.GtfsRealtime.FeedMessage;
import com.google.transit.realtime.GtfsRealtime.TripDescriptor;
import com.google.transit.realtime.GtfsRealtime.TripUpdate;
import com.google.transit.realtime.GtfsRealtime.TripUpdate.StopTimeUpdate;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** Turns the raw bytes of a GTFS-realtime feed into a LiveFeedSnapshot. */
public class LiveFeedParser {

    private LiveFeedParser() {
    }

    public static LiveFeedSnapshot parse(LiveFeed feed, byte[] feedBytes) throws InvalidProtocolBufferException {
        FeedMessage message = FeedMessage.parseFrom(feedBytes);
        Instant feedTimestamp = Instant.ofEpochSecond(message.getHeader().getTimestamp());

        List<LiveTrip> trips = new ArrayList<>();
        for (FeedEntity entity : message.getEntityList()) {
            // The feeds also hold vehicle entries (which stop a train is at). We read only trip updates for now.
            if (!entity.hasTripUpdate()) {
                continue;
            }
            LiveTrip trip = toLiveTrip(entity.getTripUpdate());
            trips.add(trip);
        }
        return new LiveFeedSnapshot(feed, feedTimestamp, trips);
    }

    private static LiveTrip toLiveTrip(TripUpdate tripUpdate) {
        TripDescriptor tripDescriptor = tripUpdate.getTrip();
        LocalDate startDate = LocalDate.parse(tripDescriptor.getStartDate(), DateTimeFormatter.BASIC_ISO_DATE);

        List<LiveStopTime> upcomingStops = new ArrayList<>();
        for (StopTimeUpdate stopTimeUpdate : tripUpdate.getStopTimeUpdateList()) {
            upcomingStops.add(toLiveStopTime(stopTimeUpdate));
        }
        return new LiveTrip(tripDescriptor.getTripId(), tripDescriptor.getRouteId(), startDate, upcomingStops);
    }

    private static LiveStopTime toLiveStopTime(StopTimeUpdate stopTimeUpdate) {
        Instant arrivalTime = null;
        if (stopTimeUpdate.hasArrival()) {
            arrivalTime = Instant.ofEpochSecond(stopTimeUpdate.getArrival().getTime());
        }
        Instant departureTime = null;
        if (stopTimeUpdate.hasDeparture()) {
            departureTime = Instant.ofEpochSecond(stopTimeUpdate.getDeparture().getTime());
        }
        return new LiveStopTime(stopTimeUpdate.getStopId(), arrivalTime, departureTime);
    }
}
