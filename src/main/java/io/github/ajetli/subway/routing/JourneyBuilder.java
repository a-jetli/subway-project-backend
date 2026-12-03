package io.github.ajetli.subway.routing;

import io.github.ajetli.subway.routing.Journey.Leg;
import io.github.ajetli.subway.routing.Journey.LegType;
import io.github.ajetli.subway.routing.Timetable.Run;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.Stop;
import io.github.ajetli.subway.schedule.Trip;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/** Turns the label chain a planner ends with into a Journey a person can read. */
class JourneyBuilder {

    private final Schedule schedule;

    JourneyBuilder(Schedule schedule) {
        this.schedule = schedule;
    }

    Journey build(Label end, Instant requestedDeparture) {
        List<Leg> legs = new ArrayList<>();
        Label label = end;
        while (label.previous() != null) {
            if (label.kind() == Label.Kind.RIDE) {
                legs.add(rideLeg(label));
            } else if (label.kind() == Label.Kind.WALK) {
                legs.add(walkLeg(label));
            }
            label = label.previous();
        }
        Collections.reverse(legs);
        Instant departure = requestedDeparture;
        if (!legs.isEmpty()) {
            departure = legs.get(0).departure();
        }
        return new Journey(requestedDeparture, departure, Instant.ofEpochSecond(end.time()), end.rideCount(), legs);
    }

    private Leg rideLeg(Label label) {
        Run run = label.run();
        Trip trip = run.trip();
        String fromStationId = label.previous().stationId();
        String directionLabel = schedule.directionLabel(fromStationId, trip.direction()).orElse(null);
        Instant departure = Instant.ofEpochSecond(run.departures()[label.boardIndex()]);
        Instant arrival = Instant.ofEpochSecond(label.time());
        return new Leg(LegType.RIDE, trip.routeId(), directionLabel, trip.headsign(), trip.tripId(),
                fromStationId, stationName(fromStationId), departure, label.stationId(), stationName(label.stationId()), arrival);
    }

    private Leg walkLeg(Label label) {
        Label from = label.previous();
        return new Leg(LegType.WALK, null, null, null, null,
                from.stationId(), stationName(from.stationId()), Instant.ofEpochSecond(from.time()),
                label.stationId(), stationName(label.stationId()), Instant.ofEpochSecond(label.time()));
    }

    private String stationName(String stationId) {
        Optional<Stop> station = schedule.findStop(stationId);
        if (station.isEmpty()) {
            return stationId;
        }
        return station.get().name();
    }
}
