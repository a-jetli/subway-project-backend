package io.github.ajetli.subway.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.ajetli.subway.alerts.ClosedTrack;
import io.github.ajetli.subway.alerts.ClosedTrackParser;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ScheduleParser;
import io.github.ajetli.subway.schedule.ServiceTime;
import io.github.ajetli.subway.schedule.TestScheduleZip;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Builds thousands of small random subways and checks every answer against BruteForcePlanner.
 * The subways are nastier than the real one on purpose: trains overtake each other, share departure times,
 * run past midnight, and skip days. A failure prints the seed, which rebuilds the same subway.
 */
class RandomNetworkTest {

    private static final int NETWORKS = 2000;
    private static final int STATIONS = 7;
    // 10:50 PM in New York on Monday.
    private static final Instant MONDAY_10_50_PM = Instant.parse("2026-11-24T03:50:00Z");
    private static final Duration WINDOW = Duration.ofHours(12);

    @TempDir
    Path folder;

    @Test
    void leavingLaterArrivesTheSameAndIsAsLateAsPossible() throws Exception {
        for (int seed = 0; seed < NETWORKS; seed++) {
            Random random = new Random(seed);
            Schedule schedule = randomSchedule(random);
            TransitNetwork network = new TransitNetwork(schedule);
            BruteForcePlanner bruteForce = new BruteForcePlanner(schedule, LocalDate.ofInstant(MONDAY_10_50_PM, ServiceTime.NEW_YORK));
            JourneyChecker checker = new JourneyChecker(schedule, bruteForce);
            Set<String> origins = Set.of("A" + random.nextInt(STATIONS));
            Set<String> destinations = Set.of("A" + random.nextInt(STATIONS));
            long windowEnd = MONDAY_10_50_PM.plus(Duration.ofHours(5)).getEpochSecond();

            List<BruteForcePlanner.Answer> expected = bruteForce.plan(origins, destinations, MONDAY_10_50_PM, windowEnd);
            TripPlan plan = new TripPlanner(network).plan(origins, destinations, MONDAY_10_50_PM, ClosedTrack.NONE);

            if (expected.isEmpty()) {
                continue;
            }
            assertEquals(expected.size(), plan.journeys().size(), "seed " + seed);
            for (int index = 0; index < expected.size(); index++) {
                Journey journey = plan.journeys().get(index);
                BruteForcePlanner.Answer wanted = expected.get(index);
                assertEquals(wanted, new BruteForcePlanner.Answer(journey.rides(), journey.arrival().getEpochSecond()), "seed " + seed);
                assertEquals("", checker.problemWith(journey, origins, destinations, MONDAY_10_50_PM), "seed " + seed);
                boolean singleRide = journey.rides() == 1 && journey.legs().size() == 1;
                if (singleRide) {
                    // No change to keep spare time at, so it must be the very last train that arrives in time.
                    assertEquals(false, bruteForce.canStillMakeIt(origins, destinations, journey.departure().plusSeconds(1), windowEnd, wanted),
                            "a later train also makes it, seed " + seed);
                }
            }
        }
    }

    @Test
    void everyRaptorOptionAndDijkstraArrivalMatchesBruteForce() throws Exception {
        for (int seed = 0; seed < NETWORKS; seed++) {
            Random random = new Random(seed);
            Schedule schedule = randomSchedule(random);
            // Between 10:50 PM Monday and 12:50 AM Tuesday: after midnight, Monday's trains are yesterday's.
            Instant departure = MONDAY_10_50_PM.plusSeconds(60L * random.nextInt(121));
            LocalDate day = LocalDate.ofInstant(departure, ServiceTime.NEW_YORK);
            ClosedTrack closedTrack = randomClosure(random);
            BruteForcePlanner bruteForce = new BruteForcePlanner(schedule, day, closedTrack);
            JourneyChecker checker = new JourneyChecker(schedule, bruteForce);
            TransitNetwork network = new TransitNetwork(schedule);
            Timetable timetable = new Timetable(network, departure, WINDOW, closedTrack);
            Set<String> origins = Set.of("A" + random.nextInt(STATIONS));
            Set<String> destinations = Set.of("A" + random.nextInt(STATIONS));
            long windowEnd = departure.plus(WINDOW).getEpochSecond();

            List<BruteForcePlanner.Answer> expected = bruteForce.plan(origins, destinations, departure, windowEnd);
            List<Journey> journeys = new RaptorPlanner(network).plan(timetable, origins, destinations, departure);
            Optional<Journey> dijkstra = new DijkstraPlanner(network).plan(timetable, origins, destinations, departure);

            List<BruteForcePlanner.Answer> actual = new ArrayList<>();
            for (Journey journey : journeys) {
                actual.add(new BruteForcePlanner.Answer(journey.rides(), journey.arrival().getEpochSecond()));
                assertEquals("", checker.problemWith(journey, origins, destinations, departure), "RAPTOR, seed " + seed);
            }
            assertEquals(expected, actual, "RAPTOR, seed " + seed);
            assertEquals(!expected.isEmpty(), dijkstra.isPresent(), "Dijkstra, seed " + seed);
            if (dijkstra.isPresent()) {
                long best = expected.get(expected.size() - 1).arrival();
                assertEquals(best, dijkstra.get().arrival().getEpochSecond(), "Dijkstra, seed " + seed);
                assertEquals("", checker.problemWith(dijkstra.get(), origins, destinations, departure), "Dijkstra, seed " + seed);
            }
        }
    }

    /** Half the time, the line is closed at a few stations for an hour or so, sometimes in one direction. */
    private static ClosedTrack randomClosure(Random random) {
        if (random.nextBoolean()) {
            return ClosedTrack.NONE;
        }
        long start = MONDAY_10_50_PM.getEpochSecond() + 60L * random.nextInt(120);
        long end = start + 60L * (10 + random.nextInt(120));
        List<String> informed = new ArrayList<>();
        for (int station = 0; station < STATIONS; station++) {
            if (random.nextBoolean()) {
                String direction = random.nextInt(4) == 0 ? ",\"direction_id\":" + random.nextInt(2) : "";
                informed.add("{\"route_id\":\"1\",\"stop_id\":\"A" + station + "\"" + direction + "}");
            }
        }
        String json = "{\"entity\":[{\"alert\":{\"active_period\":[{\"start\":" + start + ",\"end\":" + end + "}],"
                + "\"informed_entity\":[" + String.join(",", informed) + "],"
                + "\"transit_realtime.mercury_alert\":{\"alert_type\":\"Part Suspended\"}}}]}";
        return ClosedTrackParser.parse(json.getBytes());
    }

    private Schedule randomSchedule(Random random) throws Exception {
        StringBuilder stops = new StringBuilder("stop_id,stop_name,stop_lat,stop_lon,location_type,parent_station\n");
        StringBuilder stations = new StringBuilder("GTFS Stop ID,Complex ID,North Direction Label,South Direction Label\n");
        StringBuilder transfers = new StringBuilder("from_stop_id,to_stop_id,transfer_type,min_transfer_time\n");
        for (int station = 0; station < STATIONS; station++) {
            stops.append("A" + station + ",Station " + station + ",40,-73,1,\n");
            stops.append("A" + station + "S,Station " + station + ",40,-73,,A" + station + "\n");
            stations.append("A" + station + "," + (random.nextInt(4) == 0 ? "shared" : "own" + station) + ",North,South\n");
            if (random.nextBoolean()) {
                transfers.append("A" + station + ",A" + station + ",2," + 60 * random.nextInt(6) + "\n");
            }
            for (int other = 0; other < station; other++) {
                if (random.nextInt(6) == 0) {
                    int seconds = 60 * random.nextInt(15);
                    transfers.append("A" + station + ",A" + other + ",2," + seconds + "\n");
                    transfers.append("A" + other + ",A" + station + ",2," + seconds + "\n");
                }
            }
        }
        StringBuilder trips = new StringBuilder("route_id,trip_id,service_id,trip_headsign,direction_id\n");
        StringBuilder times = new StringBuilder("trip_id,stop_id,arrival_time,departure_time,stop_sequence\n");
        int lines = 1 + random.nextInt(5);
        int tripNumber = 0;
        for (int line = 0; line < lines; line++) {
            List<Integer> path = randomPath(random);
            int trains = 1 + random.nextInt(4);
            for (int train = 0; train < trains; train++) {
                String tripId = "T" + tripNumber++;
                trips.append("1," + tripId + "," + (random.nextInt(5) == 0 ? "Tuesdays" : "Weekday") + ",End,1\n");
                // From 10:45 PM to about 1 AM, so many trips pass 24:00.
                int minute = 22 * 60 + 45 + random.nextInt(120);
                if (random.nextInt(4) == 0) {
                    // Just after midnight on its own service day, so tomorrow's trains matter too.
                    minute = random.nextInt(120);
                }
                for (int index = 0; index < path.size(); index++) {
                    int departure = minute + random.nextInt(3);
                    times.append(tripId + ",A" + path.get(index) + "S," + clock(minute) + "," + clock(departure) + "," + index + "\n");
                    minute = departure + random.nextInt(25);
                }
            }
        }
        Map<String, String> files = TestScheduleZip.validFiles();
        files.put("stops.txt", stops.toString());
        files.put("trips.txt", trips.toString());
        files.put("stop_times.txt", times.toString());
        files.put("transfers.txt", transfers.toString());
        files.put("calendar.txt", "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n"
                + "Weekday,1,1,1,1,1,0,0,20261101,20270515\nTuesdays,0,1,0,0,0,0,0,20261101,20270515\n");
        files.put("calendar_dates.txt", "service_id,date,exception_type\n");
        Path zip = TestScheduleZip.write(folder.resolve("random.zip"), files);
        Path stationsFile = Files.writeString(folder.resolve("random.csv"), stations.toString());
        return ScheduleParser.parse(zip, stationsFile);
    }

    private static List<Integer> randomPath(Random random) {
        List<Integer> stations = new ArrayList<>();
        for (int station = 0; station < STATIONS; station++) {
            stations.add(station);
        }
        Collections.shuffle(stations, random);
        return new ArrayList<>(stations.subList(0, 2 + random.nextInt(STATIONS - 1)));
    }

    private static String clock(int minutes) {
        return String.format("%02d:%02d:00", minutes / 60, minutes % 60);
    }
}
