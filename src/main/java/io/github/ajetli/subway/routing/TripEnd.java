package io.github.ajetli.subway.routing;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Where a trip starts or ends: a station complex, or a place such as an address.
 *
 * A complex is its stations, each 0 seconds away: walking from the street to the platform counts as nothing.
 * A place is the stations a rider can walk to from it, each with its walk in seconds.
 *
 * @param atPlace true for a place. The planner then adds a walk between the place and the station.
 */
public record TripEnd(Map<String, Integer> walkSecondsByStationId, boolean atPlace) {

    public TripEnd {
        walkSecondsByStationId = Map.copyOf(walkSecondsByStationId);
    }

    public static TripEnd stations(Set<String> stationIds) {
        Map<String, Integer> noWalk = new HashMap<>();
        for (String stationId : stationIds) {
            noWalk.put(stationId, 0);
        }
        return new TripEnd(noWalk, false);
    }

    public static TripEnd place(Map<String, Integer> walkSecondsByStationId) {
        return new TripEnd(walkSecondsByStationId, true);
    }

    /** Sorted, so the same search always looks at stations in the same order and breaks ties the same way. */
    public Set<String> stationIds() {
        return new TreeSet<>(walkSecondsByStationId.keySet());
    }

    public boolean includes(String stationId) {
        return walkSecondsByStationId.containsKey(stationId);
    }

    /** The walk between this end's place and the station. Only call it for a station this end includes. */
    public int walkSeconds(String stationId) {
        return walkSecondsByStationId.get(stationId);
    }
}
