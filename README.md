# subway-project-backend

The backend for a live NYC subway map and trip planner. It loads MTA's subway schedule, follows MTA's live train feeds, matches live trains to the schedule, plans trips, and serves the results as JSON. The React frontend, a live map with station boards and line sheets, lives in its own repo, `subway-frontend`.

Data comes from the MTA and is passed on through this server. The MTA does not endorse this project.

## Requirements

- Java 25 and Maven
- Docker, for the local Postgres

Maven uses whatever Java `JAVA_HOME` points to. If `mvn -version` shows a Java other than 25, set `JAVA_HOME` to your Java 25 install.

## Run it

1. Start Postgres:

   ```
   docker compose up -d
   ```

2. Start the backend:

   ```
   mvn compile exec:java
   ```

   The first start downloads MTA's schedule and saves it to Postgres, which took 25 to 105 seconds when measured. Later starts load it from Postgres. You should see `API ready at http://localhost:8080/api/stations`.

3. Try `http://localhost:8080/api/stations`. Press Ctrl-C to stop.

To stop Postgres and keep its data, run `docker compose down`.

## Run it in Docker

The `Dockerfile` builds the backend into an image, and the `app` service in `docker-compose.yml` runs it beside Postgres. Plain `docker compose up -d` still starts only Postgres; the `app` profile adds the backend:

```
docker compose --profile app up -d --build
```

The API is then at `http://localhost:8080`, reachable only from the same machine. To stop it, run `docker compose --profile app down`.

## Settings

Environment variables, all optional for local use. With Docker, put them in a `.env` file next to `docker-compose.yml`.

| Variable | Default | Does |
|---|---|---|
| `SUBWAY_DB_URL`, `SUBWAY_DB_USER`, `SUBWAY_DB_PASSWORD` | the local Docker Postgres | where the database is. Set a real password on a server |
| `SUBWAY_ALLOWED_ORIGIN` | `*` (any website) | the one website allowed to read the API from a browser, such as `https://subway.example.com` |
| `SUBWAY_NOMINATIM_URL` | OpenStreetMap's Nominatim | the place search server; empty turns place search off |

## Test it

```
mvn test
```

The database tests need the Postgres from `docker compose up -d`. Without it they are skipped, not failed, unless `SUBWAY_REQUIRE_DB=true` is set, as GitHub Actions does on every push.

## API

| Endpoint | Returns |
|---|---|
| `GET /api/stations` | every station complex, with its `groupId` |
| `GET /api/stations/{complexId}/arrivals` | trains due at one complex in the next hour, live times over scheduled |
| `GET /api/routes` | every line, with its colors |
| `GET /api/lines` | every line's ordered station paths, including express patterns and branches, in the southbound direction |
| `GET /api/tracks` | one simplified track curve per pair of neighboring stations that has a shape, ordered as in `/api/lines` |
| `GET /api/trains` | where every live train was last seen, with the timetable times around its next stop |
| `GET /api/status` | how old each live feed is |
| `GET /api/alerts` | MTA's service alerts in effect now, with their lines and stations |
| `GET /api/places?q=` | up to 5 places matching typed text, through OpenStreetMap's Nominatim, cached. Call it only when the rider submits, never while typing (Nominatim's rules) |
| `GET /api/trips?from=&to=&leaveAt=` | ways to get from one station or place to another, around closed track. `from` and `to` are a `complexId`, a `groupId` (like `164+318`), or `latitude,longitude`; `leaveAt` (optional) is a time like `2026-12-04T18:30:00Z` |

Responses are gzipped when the client asks for it, as browsers do. With curl, add `--compressed`.

Place search uses https://nominatim.openstreetmap.org; with `SUBWAY_NOMINATIM_URL` empty, cached searches still answer. Search results © OpenStreetMap contributors.
