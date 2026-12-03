package io.github.ajetli.subway.schedule;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class ServiceTimeTest {

    @Test
    void countsFromMidnightOnANormalDay() {
        Instant time = ServiceTime.toInstant(LocalDate.of(2026, 11, 23), 11 * 3600 + 4 * 60);

        assertEquals(Instant.parse("2026-11-23T16:04:00Z"), time);
    }

    @Test
    void timesPast24HoursLandOnTheNextDay() {
        Instant time = ServiceTime.toInstant(LocalDate.of(2026, 11, 23), 25 * 3600 + 30 * 60);

        assertEquals(Instant.parse("2026-11-24T06:30:00Z"), time);
    }

    @Test
    void countsFromNoonMinus12HoursWhenClocksFallBack() {
        // Clocks went from 2 AM back to 1 AM on Nov 1 2026, so noon minus 12 hours was 1 AM daylight time,
        // which is 05:00 UTC. A plain "midnight" would have been 04:00 UTC.
        Instant time = ServiceTime.toInstant(LocalDate.of(2026, 11, 1), 0);

        assertEquals(Instant.parse("2026-11-01T05:00:00Z"), time);
    }
}
