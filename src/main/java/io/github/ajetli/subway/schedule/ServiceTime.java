package io.github.ajetli.subway.schedule;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/** Turns a schedule time (a service day plus seconds after its start) into a real moment. */
public class ServiceTime {

    public static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    private ServiceTime() {
    }

    /** One date and the epoch second its times count from. */
    public record ServiceDay(LocalDate date, long start) {
    }

    public static List<ServiceDay> serviceDaysBetween(LocalDate firstDate, LocalDate lastDate) {
        List<ServiceDay> serviceDays = new ArrayList<>();
        for (LocalDate date = firstDate; !date.isAfter(lastDate); date = date.plusDays(1)) {
            long start = toInstant(date, 0).getEpochSecond();
            serviceDays.add(new ServiceDay(date, start));
        }
        return List.copyOf(serviceDays);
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
