# NYC Subway Map (backend)

**Live: https://subway.ajetli.com**

This is the backend for a live map of the New York City subway and a trip planner. It downloads the MTA's subway timetable and follows its live train feeds, works out which live train is which scheduled trip, and plans trips from any station or address to any other. Everything goes out as JSON to the React frontend, which lives in its own repo.

The MTA publishes two kinds of data that don't line up on their own. The timetable says every trip that should run for the next few months. The live feeds say where trains are right now, but they name trains differently from the timetable. Most of this project is joining those two, so a station board can say "2 min, running 1 min late" instead of just a time.

Plain Java 25 with no framework (the JDK's built-in HTTP server), PostgreSQL 18, and Docker for both.

## Run it

Needs Docker.

```
docker compose --profile app up -d --build
```

Then try http://localhost:8080/api/stations. The first start downloads the MTA's timetable and saves it to Postgres, which takes a minute or two. Later starts load it from Postgres in a couple of seconds.

`docker compose --profile app down` stops it and keeps the data.

## Run it without Docker for the app

Needs Java 25 and Maven. Postgres still runs in Docker.

```
docker compose up -d        # just Postgres
mvn compile exec:java
```

Wait for `API ready at http://localhost:8080/api/stations`. Ctrl-C stops it. If `mvn -version` shows a Java other than 25, point `JAVA_HOME` at a Java 25 install.

## Settings

All optional when running locally. With Docker, put them in a `.env` file next to `docker-compose.yml`.

```
SUBWAY_DB_URL, SUBWAY_DB_USER, SUBWAY_DB_PASSWORD
                        where Postgres is. Defaults to the local Docker one
SUBWAY_ALLOWED_ORIGIN   the one website allowed to read the API from a browser,
                        like https://subway.ajetli.com. Defaults to * (any site)
SUBWAY_NOMINATIM_URL    the place search server. Empty turns place search off
```

## What it does

The timetable is the MTA's "supplemented" GTFS zip: every trip for the next few months, with this week's planned changes already merged in. It's about 2.3 million rows of stop times. The backend saves it to Postgres in one transaction, keeps the newest two versions so a bad download can fall back to the last good one, and loads the current one into memory. Every request reads memory, never Postgres. A second timer checks for a new version every hour and skips saving when the download hasn't changed.

The live feeds are 8 GTFS-realtime feeds, one per group of lines, in Google's protobuf format. They're downloaded together every 15 seconds. A feed that fails or sends something broken keeps its last good copy, and one that's more than 10 minutes old gets dropped. Each train's last known position also goes to Postgres, so a restart doesn't blank the map.

Matching a live train to its scheduled trip is the fiddly part. The timetable calls a trip `BFA26GEN-G057-Weekday-00_066400_G..N14R` and the live feed calls the same train `066400_G..N14R`. The matcher compares the shared ending and the day the trip runs, then falls back through stricter rules (start time, line and direction; a few D trains named after their second stop; IDs that read a day ahead late at night). It refuses to guess when two trips still fit. It matched 95% of live trains when measured. The rest still show their live times, just without a delay.

Alerts are downloaded every minute. Ones that say a line or a stretch of track is suspended become closed track, which the trip planner routes around.

Endpoints, all GET:

```
/api/stations                       every station complex (all of Times Sq is one)
/api/stations/{complexId}/arrivals  trains due in the next hour, live times over scheduled
/api/routes                         every line, with its colors
/api/lines                          each line's stations in order, branches included
/api/tracks                         the real track curve between neighboring stations
/api/trains                         where every live train was last seen
/api/status                         how old each live feed is
/api/alerts                         the MTA's alerts in effect now
/api/places?q=                      places matching typed text, through OpenStreetMap's Nominatim
/api/trips?from=&to=&leaveAt=       ways to get from one station or address to another
```

`from` and `to` take a `complexId`, a station group like `164+318` (34 St-Penn Station on 7 Av and 8 Av), or `latitude,longitude`. `leaveAt` is optional, as a time like `2026-12-04T18:30:00Z`. Responses are gzipped when the client asks; with curl, add `--compressed`.

## Trip planning

Trips are planned with RAPTOR, an algorithm built for timetables. It works in rounds: first every station you can reach with one train and the earliest time you'd get there, then everywhere you can reach from those with a second train, and so on. Each round that gets you there sooner becomes an option, like "direct, 9:36" versus "one change, 9:30". A whole plan took 15 to 22 ms on a laptop.

Time-dependent Dijkstra was built too, and the two were compared on 1,500 real trips. They gave the same answers and RAPTOR was 4 to 10 times faster, so Dijkstra got cut.

A few rules sit on top. Once it has the earliest arrival, it looks for the latest you could leave and still make it, with 3 spare minutes at each change. It never offers a walk-only trip. An address walks to every station within 800 m (or the 3 closest if none are that close), at average walking speed plus 20% for crossings.

## Place search

Nominatim's public server has strict rules: at most one request a second for the whole app, cached results, and no search-as-you-type. So the frontend searches only when you press Enter, every answer is cached in Postgres for about six months, and one lock keeps Nominatim calls a second apart. A search that would wait more than 2 seconds gets a "busy, try again".

## Layout

```
src/main/java/io/github/ajetli/subway/
  Main.java      starts everything: loads the timetable, starts the timers and the server
  schedule/      downloads, parses, saves and loads the timetable
  realtime/      live feeds, saved train positions, matching live trains to the timetable
  arrivals/      what's due at a station, live over scheduled
  routing/       the trip planner
  alerts/        MTA alerts, and which track they close
  places/        place search and its cache
  api/           the HTTP server and the JSON it sends
src/main/resources/
  schema.sql            the Postgres tables
  station-groups.txt    stations riders treat as one that the MTA keeps separate
```

## Tests

```
mvn test
```

The database tests need the Postgres from `docker compose up -d`. Each one makes its own throwaway schema, so they never touch the app's tables. Without Postgres they skip, unless `SUBWAY_REQUIRE_DB=true` is set, which CI does, so a broken database can't pass as green.

The planner has a test that builds 2,000 small random subways and checks every answer against a slow brute-force planner that tries every train in every order. The two share no code, so a bug can't hide by being in both.

CI runs everything on each push against a Postgres container, then deploys `main` to the server.

## Notes

Timetable times can go past midnight. A Monday train at 1:30 AM Tuesday is written `25:30:00`, because it belongs to Monday's timetable day. That day starts at noon minus 12 hours, which is 11 PM the night before on the day the clocks spring forward. One class handles that so nothing else needs a daylight saving rule.

Trips are planned from the timetable only, so a late train doesn't change the plan yet. Alerts that close a stretch without naming its stations don't close anything in the planner. Staten Island has no route to anywhere else, because the ferry isn't in the subway data.

Data comes from the MTA and is passed on through this server. The MTA doesn't endorse this project. Place search results © OpenStreetMap contributors.
