package io.github.ajetli.subway.alerts;

import java.time.Instant;

/** When an alert applies, from start up to but not including end. An open-ended period has end Instant.MAX. */
public record ActivePeriod(Instant start, Instant end) {

    public boolean contains(Instant moment) {
        return !moment.isBefore(start) && moment.isBefore(end);
    }

    public boolean isOpenEnded() {
        return end.equals(Instant.MAX);
    }
}
