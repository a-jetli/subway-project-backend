# How route planning and train matching work

This page explains two parts of the backend in plain words, then shows how to debug them:

- **Route planning** finds the trains to take from one station to another (`routing/`).
- **Train matching** works out which scheduled train a live train is (`realtime/TripMatcher`).

## Words you need

| Word | Meaning | In the code |
|---|---|---|
| Trip | One timetable entry: "the 1 that leaves 242 St at 8:00 on weekdays" | `Trip` |
| Run | That trip on one real day | `Timetable.Run` |
| Station | One line group's stop, such as Times Sq on the 1 2 3 | a parent `Stop` |
| Complex | The whole station as a rider sees it, such as all of Times Sq | `StationComplex` |
| Pattern | A list of stations in order, plus every trip that stops at exactly those | `Pattern` |
| Round | One more train ride | `RaptorPlanner` |

## Route planning

The planner uses an algorithm called RAPTOR. It answers: "If I leave now, how soon can I get there with one train? With two? With three?"

### The idea, with an example

You are at 242 St at 7:55 and want 231 St. The 1 leaves at 8:00 and stops at 238 St (8:10) and 231 St (8:20). A 2 leaves 238 St at 8:12 and reaches 231 St at 8:15. Changing trains at 238 St takes 1 minute.

1. **Start.** You can board at 242 St from 7:55.
2. **Round 1, one train.** Ride every train you can board and write down the earliest arrival at each stop: 238 St at 8:10, 231 St at 8:20. That is the first answer: one train, 8:20.
3. **Get ready for the next round.** You reach 238 St at 8:10 and need 1 minute to change, so you can board there from 8:11.
4. **Round 2, two trains.** The 2 leaves 238 St at 8:12, so you catch it and reach 231 St at 8:15. That beats 8:20, so it is the second answer: two trains, 8:15.
5. **Stop** when a round improves nothing, or after 8 trains.

Each extra train is listed only if it gets you there sooner. `PlannerTest` contains this exact example.

### What each class does

1. `TransitNetwork` reads the schedule once. It groups trips into patterns and reads how long walks and changes take.
2. `Timetable` picks the runs near your departure, using real clock times.
3. `RunGroup` holds the runs of one pattern where no train overtakes another.
4. `RaptorPlanner` does the rounds. Each step it takes is a `Label` that points back to the step before.
5. `JourneyBuilder` follows those labels back to the start and turns them into rides and walks.
6. `TripPlanner` is what the app asks. It runs RAPTOR several times to add the rules in the next two sections.

### Leaving as late as possible

RAPTOR finds the soonest arrival, and leaving right now is not always needed for it. `TripPlanner` keeps the arrival and looks for the latest departure that still makes it, with 3 spare minutes at every change. It halves the range of departures at each look, the way you would find a word in a dictionary.

If no plan has 3 spare minutes everywhere, the original plan stays. The exception is a plan with a wait over 30 minutes: then a tight change beats hours on a platform. `Journey.longestWait` says where the longest wait is and until when.

### Closed lines

MTA's alerts say which lines are closed. The timetable doesn't always know: on November 30, 2026 it still listed 162 C trains for the Saturday the alerts called the C suspended. So closures from the alerts always win, and no journey ever uses closed track.

`ClosedTrackParser` reads MTA's own `alert_type`. The standard `effect` field is always "unknown". Only these types close anything, with or without `Planned - ` in front:

- `Suspended` closes the whole line.
- `Part Suspended` closes a hop between two stations when the first is listed for the train's direction and the second is listed at all. Stations at the edge of a closure are listed too, and trains still reach them from outside.
- `Part Suspended` with one station listed closes every hop into or out of it, in the alert's direction. With no direction given, both are closed.

`TripPlan.closuresAvoided` holds MTA's headline for each closure that changed the answer, caused a long wait, or left no way at all.

### Choices that are easy to miss

- **Overtaking.** Boarding the first train to leave is only safe if it also arrives first. `Timetable` puts a train that overtakes another in a separate `RunGroup`, and the planner tries both.
- **Walking is one option, not the end.** If you can walk to the destination, the planner still checks whether a train is faster.
- **Time is needed to change trains.** The times come from MTA's `transfers.txt`. A station it doesn't list counts as 0 seconds.
- **Walks can chain.** The planners take one walk between trains, so `TransitNetwork` lists A to C as its own walk when you can walk A to B and then B to C.
- **One station, no transfer row.** MTA lists no transfer between South Ferry (1) and Whitehall St (R W), although they are one station. The planner uses 300 seconds there. That number is our guess.
- **You can start and end anywhere in the complex.** Walking from the street to the platform counts as 0 seconds.
- **After midnight.** A 1 AM train can belong to yesterday's timetable (25:00). `Timetable` reads yesterday, every day the search window touches, and the day after. On the day the clocks spring forward, that day's timetable starts at 11 PM the night before.
- **Two search windows.** The planner looks 5 hours ahead. If it finds nothing, it looks 24 hours ahead.
- **Whole seconds.** The planners count in whole seconds. A time like 8:00:00.5 rounds up to 8:00:01, so a train that left at 8:00:00 is never offered.
- **Same question, same answer.** Ties are broken in a fixed order, so a bug you see once you can see again.

### What it can't do yet

- It reads the timetable only. A train running late doesn't change the route.
- It ignores every alert except closures. A train that skips stops ("Downtown 1 skips 125 St") can still be suggested there.
- If an alert lists a closure's inner stations but not its edges, the hop in from each edge stays open.
- If an alert is wrong or too broad, the planner refuses trains that do run. In a check of 1,000 trips, 17 had no way at all. Of the 8 looked at closely, 7 started or ended on the Bronx part of the 4, which that weekend's alert says only shuttle buses serve. Buses aren't in the data.
- It can list an option with two more transfers to save two minutes.
- It can't cross to or from Staten Island, because the ferry isn't in the schedule.

## Train matching

The schedule and the live feeds name the same train differently. Matching joins them, so a live time can replace a scheduled one and show a delay.

A live ID such as `066400_G..N14R` has four parts:

- `066400` is the start time in hundredths of a minute after midnight. 664.00 minutes is 11:04.
- `G` is usually the line.
- `N` is north, `S` is south.
- `14R` is MTA's code for the exact path.

The schedule's ID for that train ends the same way: `BFA26GEN-G057-Weekday-00_066400_G..N14R`.

### The rules, in order

1. **Same ID.** Find trips whose ID ends with the live ID and that run on the train's start date.
2. **Same start, line and direction.** Only for a live ID with no path code, such as `069800_A..S`.
3. **Same, using the second stop's time.** Some southbound D trains are named after when they leave Bedford Park Blvd, their second stop, instead of Norwood-205 St. Every remaining stop must be on the trip, and the times less than 30 minutes apart.
4. **Give up.** The train still shows, with its live time and no delay.

These adjustments apply along the way:

- **Dots.** Staten Island is `SI.N03R` live and `SI..N03R` in the schedule. Both are treated as two dots.
- **24 hours ahead.** Late at night some live IDs are a day ahead (`282450` is 47:04). The ID as written is tried first, then 24 hours earlier. We have seen this happen but don't know why MTA does it.
- **Sanity check.** If the live and scheduled times at the first stop they share are 6 hours apart or more, it is not the same train. This is what stops a match to the wrong day.
- **Two trains, one ID.** Two 7s can leave at 6:34:30, one from Main St and one from 111 St, with the same live ID. Trips that skip one of the train's stops are ruled out. A train with only one possible trip reserves that trip before the remaining trains are paired in running order. Pairing cannot choose a trip already ruled out for that train. Comparing times alone would mix them up when one is late. Only trains on the same line count as sharing an ID: a J and a Z can carry the same ID, because MTA writes J in Z trains' IDs (and N in W trains').
- **No guessing.** If several different trips still fit, none is chosen. If they are copies with the same stops and times, they count as one, also when two trains share the ID. If two live trains still claim the same scheduled trip on the same date, both stay unmatched.
- **Newest wins.** An older or equally timestamped copy of a feed never replaces the current one. Snapshots over ten minutes old, including feeds with no timestamp, are ignored and logged as stale. A snapshot stamped more than a minute in the future is ignored too, or it would block every good copy until that time. A live time always replaces the scheduled one.

### How well it works

Measured once, on Monday November 30, 2026 at 7:52 PM, against that day's schedule: 688 of 725 live trains matched (95%). All 9 matched by the second-stop rule had every stop on the trip and were at most 11 minutes off. The two-7s rule is tested but hasn't been seen on a live pair yet: none was running. Late night hasn't been measured since November 23, with older code and worse results.

### What it can't do yet

- **About 5% of live trains don't match.** Most start a few minutes away from anything scheduled.
- **An unmatched train can appear twice on a station board,** once live and once scheduled. In one check, 370 of 11,988 arrivals had a lookalike within 5 minutes. Some of those are really two trains, and twins further apart weren't counted.
- **Two live trains with one ID share one row** in `live_train_positions`, so `/api/trains` shows only one of them.

## Debugging

Start Postgres first with `docker compose up -d`.

### A route looks wrong

1. Ask the planner directly:

   ```bash
   mvn -q compile exec:java -Dexec.mainClass=io.github.ajetli.subway.routing.RoutePlannerCli
   ```

   Type `Times Sq | Barclays | 08:30`. An empty line quits. If a name fits several stations, it lists their IDs.

2. Look up the train it named. Replace the ID in this query with part of the trip you want:

   ```bash
   docker exec subway-project-database-1 psql -U subway -d subway -c "select s.stop_sequence, s.stop_id, s.arrival_seconds from stop_times s where s.version_id = (select max(version_id) from schedule_versions) and s.trip_id like '%_066400_G..N14R' order by s.trip_id, s.stop_sequence limit 40"
   ```

   `arrival_seconds` counts from midnight. 39840 is 11:04.

3. Run the planner's own checks:

   ```bash
   mvn test -Dtest='PlannerTest,TripPlannerTest,RandomNetworkTest'
   ```

   `RandomNetworkTest` builds 2,000 small subways and compares every answer with `BruteForcePlanner`, a slow planner that shares none of the search code. A failure prints `seed N`. To replay only that subway, start its loop at `int seed = N`.

| What you see | Where to look |
|---|---|
| No route at all | Is one end on Staten Island? Otherwise `Timetable`: does the trip run that day? |
| A train that doesn't run today | `Schedule.runsOn`, then `service_calendars` and `service_changes` in Postgres |
| A connection that is too tight | The station's row in `transfers.txt`, read by `TransitNetwork.readTransfers` |
| A faster train is ignored | `RunGroup` and `RaptorPlanner.rideThrough` |
| Wrong only after midnight | `Timetable.serviceDaysCovering` |
| A line that runs is avoided | Read its alert in the planner's output, then `Closure.blocks` |
| A closed line is used | Is the alert's type one of the four in `ClosedTrackParser`? |
| Told to leave too late or too early | `TripPlanner.latestDeparture` |

### A train's delay or time looks wrong

1. Run the backend with `mvn compile exec:java`, then open `http://localhost:8080/api/stations/611/arrivals`. 611 is Times Sq.
2. Read the arrival's `source` and `delaySeconds`:

| What you see | What it means |
|---|---|
| `LIVE` with a delay | The train was matched |
| `LIVE` with `null` | No match, or the matched trip doesn't stop here |
| `UNASSIGNED` | MTA lists the trip but hasn't given it a real train |
| `SCHEDULED` | No live train claimed this trip. It may be cancelled |

3. Check the data is fresh at `http://localhost:8080/api/status`. Anything `stale` is over a minute old.
4. To test one ID, add a case to `TripMatcherTest`. Every rule above has one.
