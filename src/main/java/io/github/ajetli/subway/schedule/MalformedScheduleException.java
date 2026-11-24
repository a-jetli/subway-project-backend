package io.github.ajetli.subway.schedule;

import java.io.IOException;

/** The schedule zip opened fine but its contents break the GTFS rules we rely on. */
public class MalformedScheduleException extends IOException {

    public MalformedScheduleException(String message) {
        super(message);
    }
}
