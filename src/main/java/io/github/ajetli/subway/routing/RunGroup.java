package io.github.ajetli.subway.routing;

import io.github.ajetli.subway.routing.Timetable.Run;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Runs of one pattern in which no train ever overtakes another, in the order they run, and for which the same
 * stretches of track are closed.
 *
 * The planners board the first train to leave. That's only safe when leaving first also means arriving first
 * everywhere. If one train overtakes another, or only one of them meets a closure, Timetable puts the two in
 * different groups, and the planners try both.
 */
class RunGroup {

    private final List<Run> runs = new ArrayList<>();

    /** Adds the run unless it would overtake the last one or meets other closures. Offer runs in departure order. */
    boolean addIfItFits(Run run) {
        if (!runs.isEmpty()) {
            Run last = runs.get(runs.size() - 1);
            boolean sameClosures = Arrays.equals(run.closedInto(), last.closedInto());
            if (!sameClosures || !neverAheadOf(run, last)) {
                return false;
            }
        }
        runs.add(run);
        return true;
    }

    /** Whether the track from the station before the index-th one is closed to these runs. */
    boolean isClosedInto(int index) {
        return runs.get(0).closedInto()[index];
    }

    private static boolean neverAheadOf(Run later, Run earlier) {
        for (int index = 0; index < later.arrivals().length; index++) {
            boolean arrivesFirst = later.arrivals()[index] < earlier.arrivals()[index];
            boolean leavesFirst = later.departures()[index] < earlier.departures()[index];
            if (arrivesFirst || leavesFirst) {
                return false;
            }
        }
        return true;
    }

    /**
     * The first run to leave the index-th station at or after {@code notBefore}, or null if none does.
     * The runs are in order at every station, so it can halve the list at each look instead of reading all of it.
     */
    Run firstLeaving(int index, long notBefore) {
        int low = 0;
        int high = runs.size();
        while (low < high) {
            int middle = (low + high) / 2;
            if (runs.get(middle).departures()[index] < notBefore) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        if (low == runs.size()) {
            return null;
        }
        return runs.get(low);
    }

    int size() {
        return runs.size();
    }
}
