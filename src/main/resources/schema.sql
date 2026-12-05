-- Schedule tables come first. Every row carries the version it came from. Deleting a row in
-- schedule_versions deletes that version's rows everywhere (ON DELETE CASCADE).
-- IF NOT EXISTS makes this safe to run at every startup.

CREATE TABLE IF NOT EXISTS schedule_versions (
    version_id  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    source_file TEXT        NOT NULL,
    loaded_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- A SHA-256 of the downloaded files, so a refresh can skip saving a copy of the newest version.
-- Added after the table, so it's empty for versions saved before it existed.
ALTER TABLE schedule_versions ADD COLUMN IF NOT EXISTS content_hash TEXT;

CREATE TABLE IF NOT EXISTS stops (
    version_id        BIGINT           NOT NULL REFERENCES schedule_versions ON DELETE CASCADE,
    stop_id           TEXT             NOT NULL,
    name              TEXT             NOT NULL,
    latitude          DOUBLE PRECISION NOT NULL,
    longitude         DOUBLE PRECISION NOT NULL,
    parent_station_id TEXT,  -- NULL for a station, set for a platform
    PRIMARY KEY (version_id, stop_id)
);

CREATE TABLE IF NOT EXISTS routes (
    version_id BIGINT NOT NULL REFERENCES schedule_versions ON DELETE CASCADE,
    route_id   TEXT   NOT NULL,
    short_name TEXT   NOT NULL,
    long_name  TEXT   NOT NULL,
    color      TEXT   NOT NULL,
    text_color TEXT   NOT NULL,
    PRIMARY KEY (version_id, route_id)
);

CREATE TABLE IF NOT EXISTS trips (
    version_id BIGINT NOT NULL REFERENCES schedule_versions ON DELETE CASCADE,
    trip_id    TEXT   NOT NULL,
    route_id   TEXT   NOT NULL,
    service_id TEXT   NOT NULL,
    headsign   TEXT   NOT NULL,
    direction  TEXT   NOT NULL CHECK (direction IN ('NORTH', 'SOUTH')),
    PRIMARY KEY (version_id, trip_id)
);

-- Added after the table, so it's null for versions saved before shapes existed, and for trips with no shape.
ALTER TABLE trips ADD COLUMN IF NOT EXISTS shape_id TEXT;

-- Times are seconds after the start of the service day. They pass 86400 (24:00) for trains
-- running after midnight, which Postgres's TIME type can't hold.
CREATE TABLE IF NOT EXISTS stop_times (
    version_id        BIGINT  NOT NULL REFERENCES schedule_versions ON DELETE CASCADE,
    trip_id           TEXT    NOT NULL,
    stop_sequence     INTEGER NOT NULL,
    stop_id           TEXT    NOT NULL,
    arrival_seconds   INTEGER NOT NULL,
    departure_seconds INTEGER NOT NULL,
    PRIMARY KEY (version_id, trip_id, stop_sequence)
);

CREATE TABLE IF NOT EXISTS service_calendars (
    version_id BIGINT  NOT NULL REFERENCES schedule_versions ON DELETE CASCADE,
    service_id TEXT    NOT NULL,
    monday     BOOLEAN NOT NULL,
    tuesday    BOOLEAN NOT NULL,
    wednesday  BOOLEAN NOT NULL,
    thursday   BOOLEAN NOT NULL,
    friday     BOOLEAN NOT NULL,
    saturday   BOOLEAN NOT NULL,
    sunday     BOOLEAN NOT NULL,
    start_date DATE    NOT NULL,
    end_date   DATE    NOT NULL,
    PRIMARY KEY (version_id, service_id)
);

CREATE TABLE IF NOT EXISTS service_changes (
    version_id  BIGINT NOT NULL REFERENCES schedule_versions ON DELETE CASCADE,
    service_id  TEXT   NOT NULL,
    change_date DATE   NOT NULL,
    change_type TEXT   NOT NULL CHECK (change_type IN ('ADDED', 'REMOVED')),
    PRIMARY KEY (version_id, service_id, change_date)
);

CREATE TABLE IF NOT EXISTS transfers (
    version_id           BIGINT  NOT NULL REFERENCES schedule_versions ON DELETE CASCADE,
    from_stop_id         TEXT    NOT NULL,
    to_stop_id           TEXT    NOT NULL,
    min_transfer_seconds INTEGER NOT NULL,
    PRIMARY KEY (version_id, from_stop_id, to_stop_id)
);

-- From MTA's stations file, not the zip: which complex each station belongs to, and its platform sign text.
CREATE TABLE IF NOT EXISTS station_details (
    version_id  BIGINT NOT NULL REFERENCES schedule_versions ON DELETE CASCADE,
    station_id  TEXT   NOT NULL,
    complex_id  TEXT   NOT NULL,
    north_label TEXT   NOT NULL,  -- like "Uptown", "Queens", or "Last Stop"
    south_label TEXT   NOT NULL,  -- like "Downtown", "Hudson Yards"
    PRIMARY KEY (version_id, station_id)
);

-- Track geometry from shapes.txt, ordered by sequence within each shape_id.
CREATE TABLE IF NOT EXISTS shapes (
    version_id BIGINT           NOT NULL REFERENCES schedule_versions ON DELETE CASCADE,
    shape_id   TEXT             NOT NULL,
    sequence   INTEGER          NOT NULL,
    latitude   DOUBLE PRECISION NOT NULL,
    longitude  DOUBLE PRECISION NOT NULL,
    PRIMARY KEY (version_id, shape_id, sequence)
);

-- Where each live train was last seen. One row per train run, updated on every live refresh.
-- Rows for trains no feed has listed for a while are deleted, so the table stays small.
-- Not versioned like the schedule: it describes right now, not a timetable.
CREATE TABLE IF NOT EXISTS live_train_positions (
    trip_id          TEXT        NOT NULL,  -- MTA's live ID, like 046450_G..S14R
    start_date       DATE        NOT NULL,  -- live IDs repeat every day, so the date is part of the key
    route_id         TEXT        NOT NULL,
    stop_id          TEXT        NOT NULL,
    status           TEXT        NOT NULL CHECK (status IN ('STOPPED_AT', 'INCOMING_AT', 'IN_TRANSIT_TO')),
    position_time    TIMESTAMPTZ NOT NULL,  -- when MTA says the train was there
    seen_in_feed_at  TIMESTAMPTZ NOT NULL,  -- the newest feed that still listed the train
    assigned         BOOLEAN     NOT NULL,  -- false: MTA lists the trip but hasn't given it a real train yet
    PRIMARY KEY (trip_id, start_date)
);

-- Cached place searches from OpenStreetMap's Nominatim, keyed by the normalized query text.
-- Storing an empty list caches "nothing found" too, so repeat misses don't hit Nominatim again.
CREATE TABLE IF NOT EXISTS place_searches (
    query_key   TEXT        PRIMARY KEY,
    places      JSONB       NOT NULL,
    searched_at TIMESTAMPTZ NOT NULL
);
