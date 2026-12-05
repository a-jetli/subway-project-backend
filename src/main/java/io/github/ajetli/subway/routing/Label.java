package io.github.ajetli.subway.routing;

import io.github.ajetli.subway.routing.Timetable.Run;

/**
 * One step of a journey a planner is building: how it reached a station, at what time, and the step before.
 * Following previous back to the START label gives the whole journey in reverse.
 *
 * @param stationId   null for the rider's own place, when a trip starts or ends at an address instead of a station
 * @param time        epoch seconds: when the train pulls in (RIDE), when the walk ends (WALK), or when the
 *                    rider is ready to board after changing platforms (CHANGE)
 * @param run         RIDE only: the train ridden, boarded at boardIndex and left at alightIndex
 */
record Label(Kind kind, String stationId, long time, Label previous, Run run, int boardIndex, int alightIndex) {

    enum Kind {
        /** Standing at an origin station, or the origin place, at the departure time. */
        START,
        /** Rode a train here. */
        RIDE,
        /** Walked here from the previous label's station or place. */
        WALK,
        /** Changed platforms inside the previous label's station, ready to board another train. */
        CHANGE
    }

    static Label start(String stationId, long time) {
        return new Label(Kind.START, stationId, time, null, null, -1, -1);
    }

    static Label ride(String stationId, long arrival, Label boardedFrom, Run run, int boardIndex, int alightIndex) {
        return new Label(Kind.RIDE, stationId, arrival, boardedFrom, run, boardIndex, alightIndex);
    }

    static Label walk(String stationId, long arrival, Label walkedFrom) {
        return new Label(Kind.WALK, stationId, arrival, walkedFrom, null, -1, -1);
    }

    static Label change(String stationId, long readyTime, Label arrivedBy) {
        return new Label(Kind.CHANGE, stationId, readyTime, arrivedBy, null, -1, -1);
    }

    /** How many trains this journey has ridden so far. */
    int rideCount() {
        int rides = 0;
        Label label = this;
        while (label != null) {
            if (label.kind == Kind.RIDE) {
                rides++;
            }
            label = label.previous;
        }
        return rides;
    }
}
