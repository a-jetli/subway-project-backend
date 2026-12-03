package io.github.ajetli.subway.routing;

import io.github.ajetli.subway.alerts.ClosedTrack;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ServiceTime;
import io.github.ajetli.subway.schedule.StopTime;
import io.github.ajetli.subway.schedule.Trip;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The train runs that happen in one stretch of time, with real clock times, for one search.
 *
 * A Trip is a timetable entry that runs on many days. A Run is one trip on one day. Times are seconds
 * since 1970 in UTC (epoch seconds), plain longs, because the planners compare millions of them.
 */
public class Timetable {

    /**
     * The planners count in whole seconds. A rider asking at 8:00:00.5 can't catch a train leaving at 8:00:00,
     * so a time with a fraction of a second rounds up, never down.
     */
    static Instant roundUpToWholeSecond(Instant time) {
        Instant wholeSecond = time.truncatedTo(ChronoUnit.SECONDS);
        if (wholeSecond.equals(time)) {
            return time;
        }
        return wholeSecond.plusSeconds(1);
    }

    /**
     * One trip on one service day. arrivals[i] and departures[i] are at the pattern's i-th station.
     * closedInto[i] says the track from the station before it is closed when this train would use it.
     */
    public record Run(Trip trip, LocalDate serviceDate, long[] arrivals, long[] departures, boolean[] closedInto) {
    }

    // Departure order. The rest only breaks ties, so the same search always gives the same answer.
    private static final Comparator<Run> DEPARTURE_ORDER = Comparator
            .comparingLong((Run run) -> run.departures()[0])
            .thenComparingLong(run -> run.arrivals()[run.arrivals().length - 1])
            .thenComparing(run -> run.trip().tripId());

    private final Schedule schedule;
    private final long windowStart;
    private final long windowEnd;
    private final ClosedTrack closedTrack;
    private final Map<Pattern, List<RunGroup>> runGroupsByPattern = new HashMap<>();

    public Timetable(TransitNetwork network, Instant from, Duration window) {
        this(network, from, window, ClosedTrack.NONE);
    }

    /** Every run that leaves its first stop by {@code from + window} and hasn't finished by {@code from}. */
    public Timetable(TransitNetwork network, Instant from, Duration window, ClosedTrack closedTrack) {
        this.schedule = network.schedule();
        this.closedTrack = closedTrack;
        this.windowStart = from.getEpochSecond();
        this.windowEnd = from.plus(window).getEpochSecond();
        List<ServiceDay> serviceDays = serviceDaysCovering(from, from.plus(window));
        for (Pattern pattern : network.patterns()) {
            List<Run> runs = runsInWindow(pattern, serviceDays);
            if (!runs.isEmpty()) {
                runGroupsByPattern.put(pattern, splitWhereTrainsOvertake(runs));
            }
        }
    }

    /** One date and the epoch second its times count from. */
    private record ServiceDay(LocalDate date, long start) {
    }

    // Yesterday's trips can still run after midnight (times past 24:00). The window's last date counts too, and so
    // does the day after it: on the day the clocks spring forward, the service day starts at 11 PM the night before.
    // Runs outside the window are dropped later, so reading one day too many costs little.
    private List<ServiceDay> serviceDaysCovering(Instant from, Instant until) {
        LocalDate firstDate = LocalDate.ofInstant(from, ServiceTime.NEW_YORK).minusDays(1);
        LocalDate lastDate = LocalDate.ofInstant(until, ServiceTime.NEW_YORK).plusDays(1);
        List<ServiceDay> serviceDays = new ArrayList<>();
        for (LocalDate date = firstDate; !date.isAfter(lastDate); date = date.plusDays(1)) {
            long start = ServiceTime.toInstant(date, 0).getEpochSecond();
            serviceDays.add(new ServiceDay(date, start));
        }
        return serviceDays;
    }

    private List<Run> runsInWindow(Pattern pattern, List<ServiceDay> serviceDays) {
        List<Run> runs = new ArrayList<>();
        for (Trip trip : pattern.trips()) {
            List<StopTime> stopTimes = schedule.stopTimesForTrip(trip.tripId());
            for (ServiceDay serviceDay : serviceDays) {
                if (schedule.runsOn(trip.serviceId(), serviceDay.date()) && overlapsWindow(stopTimes, serviceDay)) {
                    runs.add(toRun(pattern, trip, serviceDay, stopTimes));
                }
            }
        }
        return runs;
    }

    private boolean overlapsWindow(List<StopTime> stopTimes, ServiceDay serviceDay) {
        StopTime firstStop = stopTimes.get(0);
        StopTime lastStop = stopTimes.get(stopTimes.size() - 1);
        long firstDeparture = serviceDay.start() + firstStop.departureSecondsAfterMidnight();
        long lastArrival = serviceDay.start() + lastStop.arrivalSecondsAfterMidnight();
        return firstDeparture <= windowEnd && lastArrival >= windowStart;
    }

    // GTFS times are seconds after the start of the service day, so each clock time is that start plus the seconds.
    private Run toRun(Pattern pattern, Trip trip, ServiceDay serviceDay, List<StopTime> stopTimes) {
        long[] arrivals = new long[stopTimes.size()];
        long[] departures = new long[stopTimes.size()];
        for (int index = 0; index < stopTimes.size(); index++) {
            StopTime stopTime = stopTimes.get(index);
            arrivals[index] = serviceDay.start() + stopTime.arrivalSecondsAfterMidnight();
            departures[index] = serviceDay.start() + stopTime.departureSecondsAfterMidnight();
        }
        return new Run(trip, serviceDay.date(), arrivals, departures, closedInto(pattern, trip, departures));
    }

    private boolean[] closedInto(Pattern pattern, Trip trip, long[] departures) {
        boolean[] closedInto = new boolean[departures.length];
        if (!closedTrack.hasClosuresOn(trip.routeId())) {
            return closedInto;
        }
        for (int index = 1; index < departures.length; index++) {
            String fromStationId = pattern.stationIds().get(index - 1);
            String toStationId = pattern.stationIds().get(index);
            closedInto[index] = closedTrack.blocks(
                    trip.routeId(), trip.direction(), fromStationId, toStationId, departures[index - 1]);
        }
        return closedInto;
    }

    private static List<RunGroup> splitWhereTrainsOvertake(List<Run> runs) {
        runs.sort(DEPARTURE_ORDER);
        List<RunGroup> groups = new ArrayList<>();
        for (Run run : runs) {
            addToFirstGroupThatFits(run, groups);
        }
        return groups;
    }

    private static void addToFirstGroupThatFits(Run run, List<RunGroup> groups) {
        for (RunGroup group : groups) {
            if (group.addIfItFits(run)) {
                return;
            }
        }
        RunGroup newGroup = new RunGroup();
        newGroup.addIfItFits(run);
        groups.add(newGroup);
    }

    /** The pattern's runs, split so that no train overtakes another inside a group. Empty if none run. */
    List<RunGroup> runGroups(Pattern pattern) {
        return runGroupsByPattern.getOrDefault(pattern, List.of());
    }

    public int runCount() {
        int total = 0;
        for (List<RunGroup> groups : runGroupsByPattern.values()) {
            for (RunGroup group : groups) {
                total += group.size();
            }
        }
        return total;
    }
}
