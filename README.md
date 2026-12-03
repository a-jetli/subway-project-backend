# subway-project-backend

The backend for a live NYC subway map and trip planner. It loads MTA's subway schedule, follows MTA's live train feeds, matches live trains to the schedule, plans trips, and serves the results as JSON. A React frontend is planned.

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

   The first start downloads MTA's schedule and saves it to Postgres, which took 45 to 105 seconds when measured. Later starts load it from Postgres. You should see `API ready at http://localhost:8080/api/stations`.

3. Try `http://localhost:8080/api/stations`. Press Ctrl-C to stop.

To stop Postgres and keep its data, run `docker compose down`.

## Test it

```
mvn test
```

The database tests need the Postgres from `docker compose up -d`. Without it they are skipped, not failed.

## API

| Endpoint | Returns |
|---|---|
| `GET /api/stations` | every station complex |
| `GET /api/stations/{complexId}/arrivals` | trains due at one complex in the next hour, live times over scheduled |
| `GET /api/routes` | every line, with its colors |
| `GET /api/trains` | where every live train was last seen |
| `GET /api/status` | how old each live feed is |

## Read more

- [Quirks, in plain English](docs/quirks.md): one bullet per surprising behavior and why it exists.
- [How route planning and train matching work](docs/how-routing-and-matching-work.md): the full detail, with debugging steps.
