package io.github.ajetli.subway.schedule;

import java.time.LocalDate;

/** A row of calendar_dates.txt: on this one date, a serviceId runs (ADDED) or doesn't (REMOVED), overriding calendar.txt. */
public record ServiceChange(String serviceId, LocalDate date, ServiceChangeType type) {
}
