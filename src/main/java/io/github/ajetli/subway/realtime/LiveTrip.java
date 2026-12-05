package io.github.ajetli.subway.realtime;

import java.time.LocalDate;
import java.util.List;

/**
 * One train in a live feed and its predicted times at the stops it hasn't reached yet.
 * assigned is false when MTA lists the trip but hasn't given it a real train yet.
 * The tripId is MTA's live ID, like "066400_G..N14R". It is only the end of the schedule's
 * trip ID, so matching the two is its own job.
 */
public record LiveTrip(String tripId, String routeId, LocalDate startDate, boolean assigned, List<LiveStopTime> upcomingStops) {

    public LiveTrip {
        upcomingStops = List.copyOf(upcomingStops);
    }
}
