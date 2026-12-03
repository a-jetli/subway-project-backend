package io.github.ajetli.subway.arrivals;

/** Where an arrival time came from. */
public enum TimeSource {
    /** The timetable. Used when no live train has claimed this trip. */
    SCHEDULED,
    /** MTA's live prediction for a real train that's running or about to. */
    LIVE,
    /** MTA lists the trip in its live feed but hasn't given it a real train yet. */
    UNASSIGNED
}
