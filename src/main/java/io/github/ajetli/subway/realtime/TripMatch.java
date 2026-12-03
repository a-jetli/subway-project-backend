package io.github.ajetli.subway.realtime;

import io.github.ajetli.subway.schedule.Trip;

/** The schedule trip a live train is running, and how we found it. */
public record TripMatch(Trip scheduledTrip, MatchMethod method) {
}
