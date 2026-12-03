package io.github.ajetli.subway.realtime;

import java.util.Optional;

/** A live train and the schedule trip it's running, if one was found. */
public record MatchedTrain(LiveTrip liveTrip, Optional<TripMatch> match) {
}
