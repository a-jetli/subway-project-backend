package io.github.ajetli.subway.api;

import io.github.ajetli.subway.arrivals.TimeSource;
import io.github.ajetli.subway.realtime.TrainStatus;
import io.github.ajetli.subway.schedule.Direction;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * Every JSON shape the API returns, in one place. Jackson turns each record into a JSON object whose
 * keys are the record's field names, so this file is the contract the frontend reads against.
 * A field marked "or null" is sent as JSON null when we don't know it.
 */
public final class ApiJson {

    private ApiJson() {
    }

    /** GET /api/stations: one whole station, like Times Sq-42 St. */
    public record Complex(
            String complexId,
            String name,
            double latitude,
            double longitude,
            Set<String> routeIds,
            List<Station> stations) {
    }

    /** One per-line station inside a complex, like the 1 2 3 platforms at Times Sq. Labels are the platform sign text, or null. */
    public record Station(
            String stationId,
            String name,
            double latitude,
            double longitude,
            Set<String> routeIds,
            String northLabel,
            String southLabel) {
    }

    /** GET /api/routes: one line with its names and colors. */
    public record Route(String routeId, String shortName, String longName, String color, String textColor) {
    }

    /** GET /api/lines: one line's station paths, all ordered in the southbound direction. */
    public record Line(String routeId, List<List<String>> paths) {
    }

    /** One train due at a platform. directionLabel and delaySeconds can be null. */
    public record Arrival(
            String routeId,
            Direction direction,
            String directionLabel,
            String headsign,
            String platformId,
            Instant time,
            TimeSource source,
            String tripId,
            Long delaySeconds) {
    }

    /** GET /api/stations/{complexId}/arrivals: trains due from {@code from} until {@code until}, soonest first. */
    public record Arrivals(String complexId, String name, Instant from, Instant until, List<Arrival> arrivals) {
    }

    /**
     * GET /api/trains: where one live train was last seen. MTA sends no GPS, only a stop and a status.
     * directionLabel, headsign, previousStop, and nextStop can be null.
     *
     * The frontend can estimate how far a moving train is between previousStop and nextStop:
     * progress = 1 - (nextStop.time - now) / (nextStop.scheduledArrival - previousStop.scheduledDeparture).
     */
    public record Train(
            String tripId,
            String routeId,
            Direction direction,
            String directionLabel,
            String headsign,
            boolean assigned,
            TrainStatus status,
            String stopId,
            String stationName,
            String complexId,
            Instant positionTime,
            Instant seenInFeedAt,
            PreviousStop previousStop,
            NextStop nextStop) {
    }

    /**
     * The stop before nextStop on the train's timetable, and when the timetable says it leaves there.
     * A train stopped at a station has that station as its previousStop. Null when the train has no
     * timetable match, or its timetable doesn't stop at nextStop (a rerouted train).
     */
    public record PreviousStop(String stopId, String stationName, String complexId, Instant scheduledDeparture) {
    }

    /**
     * The stop a train reaches next, MTA's predicted time there, and the timetable's time there.
     * A train's nextStop is null when the feed has no prediction. time can be null.
     * scheduledArrival is null when the train has no timetable match or its timetable skips this stop.
     */
    public record NextStop(String stopId, String stationName, String complexId, Instant time, Instant scheduledArrival) {
    }

    /** GET /api/status: how fresh our live data is. MTA's terms require warning users when it lags over a minute. */
    public record Status(Instant serverTime, boolean dataMayBeStale, List<FeedStatus> feeds) {
    }

    /** One live feed. feedTimestamp and ageSeconds are null if we have no good copy of it. */
    public record FeedStatus(String feed, Instant feedTimestamp, Long ageSeconds, boolean stale) {
    }

    /** GET /api/alerts: MTA's alerts in effect now. downloadedAt is null until the first alerts download succeeds. */
    public record Alerts(Instant downloadedAt, List<Alert> alerts) {
    }

    /**
     * One MTA alert in effect now. type is MTA's label, such as "Delays" or "Planned - Stops Skipped".
     * headline and description are plain text where "[A]" marks a line. description can be empty.
     * complexIds can be empty. activeUntil is null when MTA gives no end.
     */
    public record Alert(
            String alertId,
            String type,
            String headline,
            String description,
            List<String> routeIds,
            List<String> complexIds,
            Instant activeSince,
            Instant activeUntil) {
    }

    /** Any error: an unknown station, a wrong path, or a failure on our side. */
    public record Error(String error) {
    }
}
