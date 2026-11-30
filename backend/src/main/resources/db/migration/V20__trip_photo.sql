-- TRIP-ALBUM-001: photos shared inside one trip. Only members of the trip may list, read or add them; the uploader deletes.
CREATE TABLE trip_photo (
    id UUID PRIMARY KEY,
    trip_id UUID NOT NULL REFERENCES trip(id) ON DELETE CASCADE,
    uploader_user_id UUID NOT NULL REFERENCES stog_user(id) ON DELETE CASCADE,
    request_id UUID NOT NULL,
    storage_key UUID NOT NULL UNIQUE,
    byte_size BIGINT NOT NULL CHECK (byte_size BETWEEN 1 AND 4194304),
    thumbnail_byte_size BIGINT NOT NULL CHECK (thumbnail_byte_size BETWEEN 1 AND 524288),
    width INTEGER NOT NULL CHECK (width > 0),
    height INTEGER NOT NULL CHECK (height > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT trip_photo_request UNIQUE (uploader_user_id, request_id)
);
CREATE INDEX trip_photo_trip_idx ON trip_photo(trip_id, created_at DESC, id DESC);
