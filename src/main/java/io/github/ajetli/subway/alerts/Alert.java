package io.github.ajetli.subway.alerts;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * One MTA subway alert, in English. type is MTA's own label, such as "Delays" or "Planned - Stops Skipped".
 * description is empty when MTA sends none. stationIds are the stations MTA lists, which can be none.
 */
public record Alert(
        String alertId,
        String type,
        String headline,
        String description,
        List<String> routeIds,
        List<String> stationIds,
        List<ActivePeriod> activePeriods) {

    public Alert {
        routeIds = List.copyOf(routeIds);
        stationIds = List.copyOf(stationIds);
        activePeriods = List.copyOf(activePeriods);
    }

    /** The period that covers this moment. Empty if the alert doesn't apply then. */
    public Optional<ActivePeriod> periodAt(Instant moment) {
        for (ActivePeriod period : activePeriods) {
            if (period.contains(moment)) {
                return Optional.of(period);
            }
        }
        return Optional.empty();
    }
}
