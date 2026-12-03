package io.github.ajetli.subway.realtime;

/** How a live train was tied to its schedule trip. */
public enum MatchMethod {
    /** The live ID equals the end of the schedule trip's ID. */
    EXACT_ID,
    /** The live ID had no path code, so the start time, route and direction picked the trip. */
    START_TIME_ROUTE_DIRECTION,
    /** The same, except the live ID used the time the train leaves its second stop. */
    SECOND_STOP_TIME_ROUTE_DIRECTION
}
