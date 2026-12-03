package io.github.ajetli.subway.schedule;

public enum Direction {
    NORTH,
    SOUTH;

    // MTA platform IDs end in N or S, like 101N and 101S.
    public static Direction ofPlatform(String platformId) {
        if (platformId.endsWith("N")) {
            return NORTH;
        }
        return SOUTH;
    }

    // GTFS leaves the meaning of direction_id to each agency. In MTA's data, 0 is always a
    // northbound trip and 1 always southbound, matching the N or S in trip and platform IDs.
    static Direction fromGtfsDirectionId(String directionId) throws MalformedScheduleException {
        if (directionId.equals("0")) {
            return NORTH;
        }
        if (directionId.equals("1")) {
            return SOUTH;
        }
        throw new MalformedScheduleException("Unknown direction_id: " + directionId);
    }
}
