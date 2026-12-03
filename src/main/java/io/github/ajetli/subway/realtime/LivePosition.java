package io.github.ajetli.subway.realtime;

import java.time.Instant;
import java.time.LocalDate;

/**
 * Where one train was last seen: at, about to reach, or on its way to one stop.
 *
 * @param positionTime  when MTA says this position was true. It can be minutes old while the train
 *                      is still in the feed, for example while it waits at a station.
 * @param seenInFeedAt  the timestamp of the newest feed that still listed this train
 * @param assigned      false when MTA lists the trip but hasn't given it a real train yet
 */
public record LivePosition(
        String tripId,
        String routeId,
        LocalDate startDate,
        String stopId,
        TrainStatus status,
        Instant positionTime,
        Instant seenInFeedAt,
        boolean assigned) {
}
