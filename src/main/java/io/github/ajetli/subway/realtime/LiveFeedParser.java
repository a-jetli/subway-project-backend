package io.github.ajetli.subway.realtime;

import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.UnknownFieldSet;
import com.google.transit.realtime.GtfsRealtime.FeedEntity;
import com.google.transit.realtime.GtfsRealtime.FeedMessage;
import com.google.transit.realtime.GtfsRealtime.TripDescriptor;
import com.google.transit.realtime.GtfsRealtime.TripUpdate;
import com.google.transit.realtime.GtfsRealtime.TripUpdate.StopTimeUpdate;
import com.google.transit.realtime.GtfsRealtime.VehiclePosition;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/** Turns the raw bytes of a GTFS-realtime feed into a LiveFeedSnapshot. */
public class LiveFeedParser {

    private static final int NYCT_TRIP_FIELDS = 1001;
    private static final int IS_ASSIGNED = 2;

    private LiveFeedParser() {
    }

    public static LiveFeedSnapshot parse(LiveFeed feed, byte[] feedBytes) throws InvalidProtocolBufferException {
        FeedMessage message = FeedMessage.parseFrom(feedBytes);
        Instant feedTimestamp = Instant.ofEpochSecond(message.getHeader().getTimestamp());

        List<LiveTrip> trips = new ArrayList<>();
        List<LivePosition> positions = new ArrayList<>();
        for (FeedEntity entity : message.getEntityList()) {
            if (entity.hasTripUpdate() && hasIdAndStartDate(entity.getTripUpdate().getTrip())) {
                trips.add(toLiveTrip(entity.getTripUpdate()));
            }
            boolean hasUsableVehicle = entity.hasVehicle() && hasStopAndTime(entity.getVehicle())
                    && hasIdAndStartDate(entity.getVehicle().getTrip());
            if (hasUsableVehicle) {
                positions.add(toLivePosition(entity.getVehicle(), feedTimestamp));
            }
        }
        return new LiveFeedSnapshot(feed, feedTimestamp, trips, positions);
    }

    // The live feed calls some Staten Island trains "SS". The schedule, and so /api/routes, only knows "SI".
    private static String scheduleRouteId(TripDescriptor tripDescriptor) {
        if (tripDescriptor.getRouteId().equals("SS")) {
            return "SI";
        }
        return tripDescriptor.getRouteId();
    }

    // Without both, a train can't be told apart from yesterday's. Skipping it keeps the rest of the feed.
    private static boolean hasIdAndStartDate(TripDescriptor tripDescriptor) {
        if (tripDescriptor.getTripId().isEmpty() || !tripDescriptor.getStartDate().matches("\\d{8}")) {
            return false;
        }
        try {
            LocalDate.parse(tripDescriptor.getStartDate(), DateTimeFormatter.BASIC_ISO_DATE);
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    // A position is only useful with both a stop and the time it was true.
    private static boolean hasStopAndTime(VehiclePosition vehicle) {
        return vehicle.hasStopId() && vehicle.hasTimestamp();
    }

    private static LivePosition toLivePosition(VehiclePosition vehicle, Instant feedTimestamp) {
        TripDescriptor tripDescriptor = vehicle.getTrip();
        LocalDate startDate = LocalDate.parse(tripDescriptor.getStartDate(), DateTimeFormatter.BASIC_ISO_DATE);
        return new LivePosition(
                tripDescriptor.getTripId(),
                scheduleRouteId(tripDescriptor),
                startDate,
                vehicle.getStopId(),
                TrainStatus.valueOf(vehicle.getCurrentStatus().name()),
                Instant.ofEpochSecond(vehicle.getTimestamp()),
                feedTimestamp,
                isAssigned(tripDescriptor));
    }

    /**
     * MTA adds its own fields to each trip, under field number 1001 (defined in MTA's nyct-subway.proto).
     * The standard bindings don't know them, so protobuf keeps them as "unknown fields" we read by number.
     * Inside, field 2 is is_assigned: true once MTA has given the trip a real train.
     * A trip with no MTA fields at all is treated as assigned, since that's what nearly all live data is.
     */
    private static boolean isAssigned(TripDescriptor tripDescriptor) {
        UnknownFieldSet unknownFields = tripDescriptor.getUnknownFields();
        if (!unknownFields.hasField(NYCT_TRIP_FIELDS)) {
            return true;
        }
        List<ByteString> nyctFieldBytes = unknownFields.getField(NYCT_TRIP_FIELDS).getLengthDelimitedList();
        if (nyctFieldBytes.isEmpty()) {
            return true;
        }
        try {
            UnknownFieldSet nyctFields = UnknownFieldSet.parseFrom(nyctFieldBytes.get(0));
            if (!nyctFields.hasField(IS_ASSIGNED)) {
                // In MTA's proto file is_assigned is an optional bool, and a missing bool means false.
                return false;
            }
            List<Long> isAssignedValues = nyctFields.getField(IS_ASSIGNED).getVarintList();
            return !isAssignedValues.isEmpty() && isAssignedValues.get(0) == 1;
        } catch (InvalidProtocolBufferException e) {
            return true;
        }
    }

    private static LiveTrip toLiveTrip(TripUpdate tripUpdate) {
        TripDescriptor tripDescriptor = tripUpdate.getTrip();
        LocalDate startDate = LocalDate.parse(tripDescriptor.getStartDate(), DateTimeFormatter.BASIC_ISO_DATE);

        List<LiveStopTime> upcomingStops = new ArrayList<>();
        for (StopTimeUpdate stopTimeUpdate : tripUpdate.getStopTimeUpdateList()) {
            upcomingStops.add(toLiveStopTime(stopTimeUpdate));
        }
        return new LiveTrip(tripDescriptor.getTripId(), scheduleRouteId(tripDescriptor), startDate,
                isAssigned(tripDescriptor), upcomingStops);
    }

    private static LiveStopTime toLiveStopTime(StopTimeUpdate stopTimeUpdate) {
        Instant arrivalTime = null;
        // An event can carry only a delay and no time. Reading its time anyway would give 1970.
        if (stopTimeUpdate.hasArrival() && stopTimeUpdate.getArrival().hasTime()) {
            arrivalTime = Instant.ofEpochSecond(stopTimeUpdate.getArrival().getTime());
        }
        Instant departureTime = null;
        if (stopTimeUpdate.hasDeparture() && stopTimeUpdate.getDeparture().hasTime()) {
            departureTime = Instant.ofEpochSecond(stopTimeUpdate.getDeparture().getTime());
        }
        return new LiveStopTime(stopTimeUpdate.getStopId(), arrivalTime, departureTime);
    }
}
