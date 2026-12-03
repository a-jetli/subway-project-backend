package io.github.ajetli.subway.routing;

import io.github.ajetli.subway.routing.Journey.Leg;
import io.github.ajetli.subway.routing.Journey.LegType;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ServiceTime;
import io.github.ajetli.subway.schedule.StopTime;
import io.github.ajetli.subway.schedule.Trip;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/** Replays a journey against the timetable, the way a rider would, and says what's wrong with it. */
class JourneyChecker {

    private final Schedule schedule;
    private final BruteForcePlanner rules;

    JourneyChecker(Schedule schedule, BruteForcePlanner rules) {
        this.schedule = schedule;
        this.rules = rules;
    }

    /** An empty string when a rider could really make this journey. Otherwise the first thing that's impossible. */
    String problemWith(Journey journey, Set<String> origins, Set<String> destinations, Instant departure) {
        if (journey.departure().isBefore(departure)) {
            return "leaves before the rider asked to";
        }
        // A rider told to leave later stays put until then.
        Instant now = journey.departure();
        String at = null;
        boolean justRode = false;
        int rides = 0;
        for (Leg leg : journey.legs()) {
            boolean startsWhereRiderIs = at == null ? origins.contains(leg.fromStationId()) : at.equals(leg.fromStationId());
            if (!startsWhereRiderIs) {
                return "leg starts at " + leg.fromStationId() + " but the rider is at " + at;
            }
            if (leg.type() == LegType.RIDE) {
                Instant ready = justRode ? now.plusSeconds(rules.changeSecondsAt(at)) : now;
                if (leg.departure().isBefore(ready)) {
                    return "boards " + leg.tripId() + " at " + leg.departure() + " but is only ready at " + ready;
                }
                if (!trainReallyRuns(leg)) {
                    return "no such ride in the timetable: " + leg;
                }
                rides++;
                justRode = true;
            } else {
                int seconds = rules.walkSecondsBetween(leg.fromStationId(), leg.toStationId());
                if (!leg.departure().equals(now) || !leg.arrival().equals(now.plusSeconds(seconds))) {
                    return "walk takes the wrong time: " + leg;
                }
                justRode = false;
            }
            at = leg.toStationId();
            now = leg.arrival();
        }
        if (at != null && !destinations.contains(at)) {
            return "ends at " + at;
        }
        if (!journey.arrival().equals(now) || journey.rides() != rides) {
            return "the summary doesn't match the legs";
        }
        return "";
    }

    private boolean trainReallyRuns(Leg leg) {
        Trip trip = schedule.findTrip(leg.tripId()).orElseThrow();
        LocalDate day = LocalDate.ofInstant(leg.departure(), ServiceTime.NEW_YORK);
        for (LocalDate date : List.of(day.minusDays(1), day, day.plusDays(1))) {
            if (schedule.runsOn(trip.serviceId(), date) && visitsBoth(leg, date)) {
                return true;
            }
        }
        return false;
    }

    private boolean visitsBoth(Leg leg, LocalDate date) {
        boolean boarded = false;
        for (StopTime stopTime : schedule.stopTimesForTrip(leg.tripId())) {
            String stationId = schedule.stationIdOf(stopTime.stopId());
            Instant arrival = ServiceTime.toInstant(date, stopTime.arrivalSecondsAfterMidnight());
            Instant departure = ServiceTime.toInstant(date, stopTime.departureSecondsAfterMidnight());
            if (boarded && stationId.equals(leg.toStationId()) && arrival.equals(leg.arrival())) {
                return true;
            }
            if (stationId.equals(leg.fromStationId()) && departure.equals(leg.departure())) {
                boarded = true;
            }
        }
        return false;
    }
}
