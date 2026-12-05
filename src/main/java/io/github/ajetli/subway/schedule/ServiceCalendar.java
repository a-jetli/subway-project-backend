package io.github.ajetli.subway.schedule;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;

/** A row of calendar.txt: the weekdays a serviceId runs, between two dates. */
public record ServiceCalendar(String serviceId, Set<DayOfWeek> daysOfWeek, LocalDate startDate, LocalDate endDate) {

    public ServiceCalendar {
        daysOfWeek = Set.copyOf(daysOfWeek);
    }
}
