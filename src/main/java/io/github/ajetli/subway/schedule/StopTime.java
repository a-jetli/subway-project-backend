package io.github.ajetli.subway.schedule;

/**
 * A row of stop_times.txt: one trip's visit to one stop.
 *
 * Times count seconds from the start of the trip's service day, not clock times. They can go past
 * 24 hours: a Monday trip that reaches its last stop at 1:30 AM Tuesday has a time of 25:30:00.
 */
public record StopTime(
        String tripId,
        String stopId,
        int stopSequence,
        int arrivalSecondsAfterMidnight,
        int departureSecondsAfterMidnight) {
}
