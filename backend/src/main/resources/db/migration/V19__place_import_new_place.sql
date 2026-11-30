-- LINK-IMPORT-003: a user can add an unmatched Instagram candidate as a new common Place. Its position is borrowed from a catalog
-- place at the same road address, and the post's first photo is kept as a small JPEG thumbnail for places without a catalog image.
ALTER TABLE place_import_job ADD COLUMN thumbnail_jpeg BYTEA NULL CHECK (thumbnail_jpeg IS NULL OR octet_length(thumbnail_jpeg) <= 131072);

CREATE TABLE place_photo (
    place_id UUID PRIMARY KEY REFERENCES place(id) ON DELETE CASCADE,
    jpeg BYTEA NOT NULL CHECK (octet_length(jpeg) BETWEEN 1 AND 131072),
    source VARCHAR(20) NOT NULL CHECK (source IN ('INSTAGRAM_POST')),
    added_by_user_id UUID NULL REFERENCES stog_user(id) ON DELETE SET NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);

CREATE INDEX place_road_address_trgm_idx ON place USING gin (road_address public.gin_trgm_ops) WHERE road_address IS NOT NULL;
