# Quirks, in plain English

Each bullet covers one thing in the backend that surprises people. It says what the code does and why, in a few sentences. For planning and matching in full detail, with debugging steps, read [how-routing-and-matching-work.md](how-routing-and-matching-work.md).

## Time

- **A timetable day isn't a calendar day.** MTA writes a trip's times as hours since the start of its timetable day. A Monday train that runs past midnight stays in Monday's timetable, so 1:30 AM Tuesday is written `25:30:00`. The latest time in MTA's schedule today is `28:03:00`, which is 4:03 AM.
- **A timetable day starts at noon minus 12 hours.** That is the GTFS rule, and on a normal day it lands on midnight. On the day the clocks spring forward it lands at 11 PM the night before, and on the day they fall back at 1 AM. `ServiceTime` applies the rule in one place, so no other code needs a daylight-saving rule.
- **The planner reads an extra day on each side.** A search reads yesterday's timetable, because those trains can still run after midnight. It also reads every day the search covers, plus the day after, because of the 11 PM start. Runs outside the search are dropped right away, so the extra days cost little.
- **Whole seconds, rounded up.** The planners count in whole seconds. A request at 8:00:00.5 becomes 8:00:01, so a train that left at 8:00:00 is never offered.

## Stations

- **Platform, station, complex.** A platform is one direction of one line group, such as `127S`. A station is one line group's stop, such as `127` for the 1 2 3 at Times Sq. A complex is the whole place a rider calls one station, such as all of Times Sq. The API shows riders complexes, and the planners work with stations.
- **Complexes come from a separate MTA file.** The schedule zip doesn't say which stations form a complex. MTA's stations file does. A station missing from that file becomes its own complex named `unlisted-` plus its station ID, and startup prints a warning. Today no station is missing.
- **Unlisted walks inside a complex take 5 minutes.** MTA's transfer list misses some pairs, such as South Ferry and Whitehall St. Those get 300 seconds, the longest walk MTA lists inside Times Sq. That number is a guess.
- **Walks chain.** The planners take at most one walk between trains. So at startup, a walk from A to B followed by one from B to C is also stored as a direct walk from A to C, with the times added. If MTA lists the same walk twice, the shorter time wins.

## Route planning

- **Two planners, one in use.** `RaptorPlanner` answers trip requests. `DijkstraPlanner` is a second, different algorithm. The terminal planner uses it to cross-check RAPTOR.
- **The random network tests.** `RandomNetworkTest` builds 2,000 small made-up subways with random trains, walks, and closures. For each one, it asks the real planners for a trip and compares the answer with `BruteForcePlanner`. That is a slow planner, used only in tests, that tries every train in every order. It shares no code with the real planners, so a bug in them can't hide by also being in the checker. A failure prints a seed number, which rebuilds the same made-up subway.
- **Trains that overtake.** Boarding the first train to leave is only safe if it also arrives first. `Timetable` puts trains that overtake each other in separate `RunGroup`s, and the planner tries each group.
- **Leave as late as possible.** After it finds the fastest trip, the planner looks for the latest departure that still arrives at the same time. It keeps 3 minutes spare at each change of trains.
- **Two search windows.** The planner first looks 5 hours ahead. If it finds nothing, it looks 24 hours ahead.
- **Alerts become closed track.** `ClosedTrackParser` turns MTA's service alerts into closed track. The planner routes around it and reports which closures it avoided.

## Live trains

- **The feeds download together.** All 8 live feeds start downloading at the same moment, 15 seconds after the last refresh ended. A feed that isn't done within 10 seconds counts as failed and keeps its previous data.
- **Some feed copies are ignored.** A copy no newer than the current one is ignored. So is a copy more than 10 minutes old, or one stamped more than a minute in the future. A feed with no good copy for 10 minutes is dropped.
- **Live IDs don't match schedule IDs.** MTA's live trip IDs are a short form of the schedule's IDs. The matcher compares the shared ending plus the service day. That matched 95% of live trains on the evening of November 30, 2026.
- **Some live IDs are a day ahead.** Late at night, some IDs read as the next day. The matcher also tries the ID 24 hours earlier, and rejects a match whose live and scheduled times are 6 hours or more apart.
- **Two trains can share one ID.** Two 7s can leave at the same time from different stations with the same live ID. The matcher rules out trips that skip one of a train's stops, then pairs the rest in running order. If it still can't tell them apart, it matches neither.
- **J and Z share IDs.** MTA writes J in Z trains' IDs and N in W trains' IDs. Trains only count as sharing an ID when they are on the same line.
- **A train stays on the board until it leaves.** The arrival board keeps a train standing at the platform until its departure time. A live time replaces the scheduled time for the same train.

## Storage

- **Two schedule versions in Postgres.** Each schedule saves whole, in one transaction, and the newest 2 are kept. At startup the backend loads the newest one. It downloads a schedule only when Postgres has none.
- **Train positions live in Postgres and in memory.** Each train's last known position is saved on every refresh, so it survives a restart. If Postgres is down, `/api/trains` answers from memory, without the trains that left the feeds in the last few minutes.

## API

- **Four request threads.** The API answers up to 4 requests at the same time. Everything a request reads either never changes after it's built or sits in a map made for sharing between threads.
- **API shapes are separate records.** Every JSON response has its own record in `ApiJson`. If you rename a field inside the backend, the code fails to compile instead of quietly changing the API.
