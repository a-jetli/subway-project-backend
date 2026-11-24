package io.github.ajetli.subway.realtime;

import java.time.Instant;

/**
 * A live prediction for one upcoming stop of a train.
 * Either time can be null: MTA's feeds sometimes leave out the arrival at a trip's first stop
 * or the departure at its last.
 */
public record LiveStopTime(String stopId, Instant arrivalTime, Instant departureTime) {
}
