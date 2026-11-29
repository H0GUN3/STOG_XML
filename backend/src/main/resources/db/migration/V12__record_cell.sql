-- RECORD-CELL-001: STOG camera records, record sessions with location samples, and each user's activated H3 cells.
CREATE TABLE record_entry (
    id UUID PRIMARY KEY,
    owner_user_id UUID NOT NULL REFERENCES stog_user(id) ON DELETE CASCADE,
    trip_id UUID NULL REFERENCES trip(id) ON DELETE SET NULL,
    request_id UUID NOT NULL,
    h3_cell BIGINT NOT NULL,
    latitude NUMERIC(9,6) NOT NULL CHECK (latitude BETWEEN -90 AND 90),
    longitude NUMERIC(10,6) NOT NULL CHECK (longitude BETWEEN -180 AND 180),
    accuracy_m REAL NULL CHECK (accuracy_m IS NULL OR accuracy_m >= 0),
    captured_at TIMESTAMPTZ NOT NULL,
    memo VARCHAR(500) NULL,
    visibility VARCHAR(10) NOT NULL CHECK (visibility IN ('PRIVATE','PUBLIC')),
    storage_key UUID UNIQUE NOT NULL,
    byte_size BIGINT NOT NULL CHECK (byte_size BETWEEN 1 AND 4194304),
    width INTEGER NOT NULL CHECK (width BETWEEN 1 AND 2048),
    height INTEGER NOT NULL CHECK (height BETWEEN 1 AND 2048),
    thumbnail_byte_size BIGINT NOT NULL CHECK (thumbnail_byte_size BETWEEN 1 AND 524288),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT record_entry_request UNIQUE (owner_user_id, request_id)
);
CREATE INDEX record_entry_cell_idx ON record_entry(owner_user_id, h3_cell, captured_at DESC);
CREATE INDEX record_entry_trip_idx ON record_entry(trip_id) WHERE trip_id IS NOT NULL;

CREATE TABLE user_cell (
    owner_user_id UUID NOT NULL REFERENCES stog_user(id) ON DELETE CASCADE,
    h3_cell BIGINT NOT NULL,
    source VARCHAR(10) NOT NULL CHECK (source IN ('PHOTO','SESSION')),
    center_lat NUMERIC(9,6) NOT NULL,
    center_lng NUMERIC(10,6) NOT NULL,
    activated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (owner_user_id, h3_cell)
);
CREATE INDEX user_cell_area_idx ON user_cell(owner_user_id, center_lat, center_lng);

CREATE TABLE record_session (
    id UUID PRIMARY KEY,
    owner_user_id UUID NOT NULL REFERENCES stog_user(id) ON DELETE CASCADE,
    trip_id UUID NOT NULL REFERENCES trip(id) ON DELETE CASCADE,
    request_id UUID NOT NULL,
    status VARCHAR(10) NOT NULL CHECK (status IN ('ACTIVE','PAUSED','ENDED')),
    started_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    ended_at TIMESTAMPTZ NULL,
    CONSTRAINT record_session_request UNIQUE (owner_user_id, request_id),
    CONSTRAINT record_session_end CHECK ((status = 'ENDED') = (ended_at IS NOT NULL))
);
CREATE UNIQUE INDEX record_session_one_open_idx ON record_session(owner_user_id) WHERE status IN ('ACTIVE','PAUSED');

-- Only samples measured inside an active interval count; pausing closes the interval.
CREATE TABLE record_session_interval (
    session_id UUID NOT NULL REFERENCES record_session(id) ON DELETE CASCADE,
    opened_at TIMESTAMPTZ NOT NULL,
    closed_at TIMESTAMPTZ NULL,
    PRIMARY KEY (session_id, opened_at),
    CONSTRAINT record_session_interval_order CHECK (closed_at IS NULL OR closed_at >= opened_at)
);

CREATE TABLE record_session_sample (
    session_id UUID NOT NULL REFERENCES record_session(id) ON DELETE CASCADE,
    seq INTEGER NOT NULL CHECK (seq >= 0),
    latitude NUMERIC(9,6) NOT NULL CHECK (latitude BETWEEN -90 AND 90),
    longitude NUMERIC(10,6) NOT NULL CHECK (longitude BETWEEN -180 AND 180),
    accuracy_m REAL NOT NULL CHECK (accuracy_m >= 0),
    recorded_at TIMESTAMPTZ NOT NULL,
    h3_cell BIGINT NOT NULL,
    accepted BOOLEAN NOT NULL,
    PRIMARY KEY (session_id, seq)
);
CREATE INDEX record_session_sample_cell_idx ON record_session_sample(session_id, h3_cell) WHERE accepted;
