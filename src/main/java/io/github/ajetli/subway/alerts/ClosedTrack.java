package io.github.ajetli.subway.alerts;

import io.github.ajetli.subway.schedule.Direction;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Every closure MTA's alerts describe. The trip planner never sends a rider through one. */
public class ClosedTrack {

    public static final ClosedTrack NONE = new ClosedTrack(List.of());

    private final Map<String, List<Closure>> closuresByRouteId = new HashMap<>();

    ClosedTrack(List<Closure> closures) {
        for (Closure closure : closures) {
            List<Closure> routeClosures = closuresByRouteId.get(closure.routeId());
            if (routeClosures == null) {
                routeClosures = new ArrayList<>();
                closuresByRouteId.put(closure.routeId(), routeClosures);
            }
            routeClosures.add(closure);
        }
    }

    public boolean isEmpty() {
        return closuresByRouteId.isEmpty();
    }

    /** Lets the planner skip checking every hop of a line with no closures, which is nearly all of them. */
    public boolean hasClosuresOn(String routeId) {
        return closuresByRouteId.containsKey(routeId);
    }

    public boolean blocks(String routeId, Direction direction, String fromStationId, String toStationId, long departure) {
        for (Closure closure : closuresByRouteId.getOrDefault(routeId, List.of())) {
            if (closure.blocks(direction, fromStationId, toStationId, departure)) {
                return true;
            }
        }
        return false;
    }

    /** MTA's headline for each closure at any of these stations or closing any of these whole lines at this time. */
    public List<String> reasonsAt(Set<String> stationIds, Set<String> routeIds, long time) {
        List<String> reasons = new ArrayList<>();
        for (String routeId : new TreeSet<>(closuresByRouteId.keySet())) {
            for (Closure closure : closuresByRouteId.get(routeId)) {
                boolean isNew = !reasons.contains(closure.text());
                if (isNew && closure.isActive(time) && closure.affects(stationIds, routeIds)) {
                    reasons.add(closure.text());
                }
            }
        }
        return reasons;
    }

    /** MTA's headline for each closure blocking this hop. Empty when nothing does. */
    public List<String> reasonsBlocked(String routeId, Direction direction, String fromStationId, String toStationId, long departure) {
        List<String> reasons = new ArrayList<>();
        for (Closure closure : closuresByRouteId.getOrDefault(routeId, List.of())) {
            boolean isNew = !reasons.contains(closure.text());
            if (isNew && closure.blocks(direction, fromStationId, toStationId, departure)) {
                reasons.add(closure.text());
            }
        }
        return reasons;
    }
}
