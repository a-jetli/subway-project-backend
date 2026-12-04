package io.github.ajetli.subway.routing;

import io.github.ajetli.subway.DatabaseConfig;
import io.github.ajetli.subway.routing.Journey.Leg;
import io.github.ajetli.subway.alerts.AlertsFeed;
import io.github.ajetli.subway.alerts.ClosedTrack;
import io.github.ajetli.subway.routing.Journey.LegType;
import io.github.ajetli.subway.routing.Journey.Wait;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ScheduleStore;
import io.github.ajetli.subway.schedule.ServiceTime;
import io.github.ajetli.subway.schedule.StationComplex;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * THROWAWAY: a terminal trip planner for checking RAPTOR by hand before the trip planner goes into
 * the API. Delete it once /api/trips serves trips.
 *
 * Needs Postgres running with a saved schedule. Run with:
 *   mvn -q compile exec:java -Dexec.mainClass=io.github.ajetli.subway.routing.RoutePlannerCli
 * then type lines like "Times Sq | Atlantic Av | 08:30". Leave the time off for "now".
 */
public class RoutePlannerCli {

    private static final Duration SEARCH_WINDOW = Duration.ofHours(5);
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm").withZone(ServiceTime.NEW_YORK);

    private final Schedule schedule;
    private final TransitNetwork network;
    private final RaptorPlanner raptor;
    private final TripPlanner tripPlanner;
    private final ClosedTrack closedTrack;

    private RoutePlannerCli(Schedule schedule, ClosedTrack closedTrack) {
        this.schedule = schedule;
        this.network = new TransitNetwork(schedule);
        this.raptor = new RaptorPlanner(network);
        this.tripPlanner = new TripPlanner(network);
        this.closedTrack = closedTrack;
    }

    public static void main(String[] args) throws Exception {
        Schedule schedule = new ScheduleStore(DatabaseConfig.fromEnvironment(System.getenv()))
                .loadNewestVersion()
                .orElseThrow(() -> new IllegalStateException("Postgres has no schedule. Run the backend once first."));
        long buildStart = System.nanoTime();
        RoutePlannerCli cli = new RoutePlannerCli(schedule, downloadClosedTrack());
        System.out.println("Network: " + cli.network.patterns().size() + " patterns, built in "
                + millisSince(buildStart) + " ms");

        System.out.println("Type: from | to | HH:mm (time optional). Empty line quits.");
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in));
        String line = input.readLine();
        while (line != null && !line.isBlank()) {
            cli.answer(line);
            line = input.readLine();
        }
    }

    private static ClosedTrack downloadClosedTrack() throws InterruptedException {
        try {
            return new AlertsFeed(HttpClient.newHttpClient()).downloadClosedTrack();
        } catch (IOException e) {
            System.out.println("Couldn't read MTA's alerts, so closures aren't avoided: " + e.getMessage());
            return ClosedTrack.NONE;
        }
    }

    private void answer(String line) {
        String[] parts = line.split("\\|");
        if (parts.length < 2) {
            System.out.println("Need at least: from | to");
            return;
        }
        Optional<StationComplex> from = findComplex(parts[0].trim());
        Optional<StationComplex> to = findComplex(parts[1].trim());
        if (from.isEmpty() || to.isEmpty()) {
            return;
        }
        Instant departure = Instant.now();
        if (parts.length >= 3 && !parts[2].isBlank()) {
            LocalTime time = LocalTime.parse(parts[2].trim());
            departure = ZonedDateTime.of(LocalDate.now(ServiceTime.NEW_YORK), time, ServiceTime.NEW_YORK).toInstant();
        }
        System.out.println(from.get().name() + "  ->  " + to.get().name() + ", leaving " + CLOCK.format(departure));
        planAndPrint(from.get(), to.get(), departure);
        printPlan(from.get(), to.get(), departure);
    }

    private void planAndPrint(StationComplex from, StationComplex to, Instant departure) {
        long timetableStart = System.nanoTime();
        Timetable timetable = new Timetable(network, departure, SEARCH_WINDOW);
        System.out.println("  timetable: " + timetable.runCount() + " runs in " + millisSince(timetableStart) + " ms");

        long raptorStart = System.nanoTime();
        List<Journey> raptorJourneys = raptor.plan(timetable, stationIds(from), stationIds(to), departure);
        long raptorMillis = millisSince(raptorStart);

        System.out.println("  RAPTOR (" + raptorMillis + " ms): " + raptorJourneys.size() + " option(s)");
        for (Journey journey : raptorJourneys) {
            printJourney(journey);
        }
        System.out.println();
    }

    /** The plan a rider would get: around closures, leaving as late as possible. */
    private void printPlan(StationComplex from, StationComplex to, Instant departure) {
        TripPlan plan = tripPlanner.plan(stationIds(from), stationIds(to), departure, closedTrack);
        System.out.println("  What the rider gets:");
        for (String headline : plan.closuresAvoided()) {
            System.out.println("    closed, so avoided: " + headline);
        }
        if (plan.journeys().isEmpty()) {
            System.out.println("    No way to get there by train in the next day.");
        }
        for (Journey journey : plan.journeys()) {
            printJourney(journey);
            Wait wait = journey.longestWait();
            if (wait.isLong()) {
                System.out.println("      nothing sooner: wait at " + wait.stationName() + " until " + CLOCK.format(wait.until()));
            }
        }
        System.out.println();
    }

    private void printJourney(Journey journey) {
        int transfers = Math.max(0, journey.rides() - 1);
        System.out.println("    " + transfers + " transfer(s), leave " + CLOCK.format(journey.departure()) + ", arrive "
                + CLOCK.format(journey.arrival()) + " (" + journey.duration().toMinutes() + " min)");
        for (Leg leg : journey.legs()) {
            if (leg.type() == LegType.RIDE) {
                System.out.println("      " + CLOCK.format(leg.departure()) + "  " + leg.routeId() + " " + leg.directionLabel()
                        + " from " + leg.fromStationName() + " to " + leg.toStationName()
                        + ", arrive " + CLOCK.format(leg.arrival()) + "  [towards " + leg.headsign() + "]");
            } else {
                long walkSeconds = Duration.between(leg.departure(), leg.arrival()).toSeconds();
                // Two parts of one station can share a name, like Fulton St on the A and on the 2.
                if (leg.fromStationName().equals(leg.toStationName())) {
                    System.out.println("      change at " + leg.fromStationName() + " (" + walkSeconds + " s walk)");
                } else {
                    System.out.println("      walk from " + leg.fromStationName() + " to " + leg.toStationName()
                            + " (" + walkSeconds + " s)");
                }
            }
        }
    }

    /** A complex by ID, exact name, or the only name containing the text. Prints the choices if several match. */
    private Optional<StationComplex> findComplex(String text) {
        Optional<StationComplex> byId = schedule.findComplex(text);
        if (byId.isPresent()) {
            return byId;
        }
        String wanted = text.toLowerCase(Locale.ROOT);
        List<StationComplex> matches = new ArrayList<>();
        for (StationComplex complex : schedule.complexes()) {
            String name = complex.name().toLowerCase(Locale.ROOT);
            if (name.equals(wanted)) {
                return Optional.of(complex);
            }
            if (name.contains(wanted)) {
                matches.add(complex);
            }
        }
        if (matches.size() == 1) {
            return Optional.of(matches.get(0));
        }
        if (matches.isEmpty()) {
            System.out.println("No station matches \"" + text + "\"");
        } else {
            System.out.println("\"" + text + "\" matches several stations; use one of these IDs:");
            for (StationComplex match : matches) {
                System.out.println("  " + match.complexId() + "  " + match.name() + "  " + schedule.routeIdsAt(match.stationIds().get(0)));
            }
        }
        return Optional.empty();
    }

    private static Set<String> stationIds(StationComplex complex) {
        return new HashSet<>(complex.stationIds());
    }

    private static long millisSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
