package io.github.ajetli.subway.schedule;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/** Turns a schedule time (a service day plus seconds after its start) into a real moment. */
public class ServiceTime {

    public static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    private ServiceTime() {
    }

    /**
     * GTFS counts a service day's seconds from "noon minus 12 hours". That's midnight on most days,
     * but on the two daylight saving switch days it's 1 AM (fall) or 11 PM the night before (spring).
     */
    public static Instant toInstant(LocalDate serviceDate, int secondsAfterMidnight) {
        ZonedDateTime noon = serviceDate.atTime(12, 0).atZone(NEW_YORK);
        ZonedDateTime startOfServiceDay = noon.minusHours(12);
        return startOfServiceDay.plusSeconds(secondsAfterMidnight).toInstant();
    }
}
