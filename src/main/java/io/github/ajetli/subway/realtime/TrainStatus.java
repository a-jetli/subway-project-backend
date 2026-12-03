package io.github.ajetli.subway.realtime;

/** Where a train is relative to its stop, as MTA's feed reports it. MTA sends no GPS, only this and a stop. */
public enum TrainStatus {
    /** At the platform. */
    STOPPED_AT,
    /** About to pull in. */
    INCOMING_AT,
    /** Between the previous stop and this one. */
    IN_TRANSIT_TO
}
