-- SOCIAL-001: profiles, discovery posts (likes, comments), in-app notifications, and the region (sigungu) of each filled CELL.
ALTER TABLE stog_user
    ADD COLUMN bio VARCHAR(150) NULL,
    ADD COLUMN profile_image_key UUID NULL UNIQUE,
    ADD COLUMN profile_image_byte_size BIGINT NULL,
    ADD COLUMN profile_image_thumbnail_byte_size BIGINT NULL,
    ADD CONSTRAINT stog_user_bio_valid CHECK (bio IS NULL OR character_length(bio) BETWEEN 1 AND 150),
    ADD CONSTRAINT stog_user_profile_image_complete CHECK (
        (profile_image_key IS NULL) = (profile_image_byte_size IS NULL)
        AND (profile_image_key IS NULL) = (profile_image_thumbnail_byte_size IS NULL)
    ),
    ADD CONSTRAINT stog_user_profile_image_sizes CHECK (
        (profile_image_byte_size IS NULL OR profile_image_byte_size BETWEEN 1 AND 4194304)
        AND (profile_image_thumbnail_byte_size IS NULL OR profile_image_thumbnail_byte_size BETWEEN 1 AND 524288)
    );

-- Region of a CELL: sigungu of the nearest place within 3 km of the cell center (2026-11-02 decision). NULL when none is near.
ALTER TABLE user_cell ADD COLUMN sigungu_code VARCHAR(10) NULL;
UPDATE user_cell c SET sigungu_code = (
    SELECT p.sigungu_code FROM place p
    WHERE p.sigungu_code IS NOT NULL AND p.location IS NOT NULL
      AND public.ST_DWithin(p.location, public.ST_SetSRID(public.ST_MakePoint(c.center_lng::double precision, c.center_lat::double precision), 4326)::public.geography, 3000)
    ORDER BY public.ST_Distance(p.location, public.ST_SetSRID(public.ST_MakePoint(c.center_lng::double precision, c.center_lat::double precision), 4326)::public.geography), p.id
    LIMIT 1);
CREATE INDEX user_cell_region_idx ON user_cell(owner_user_id, sigungu_code) WHERE sigungu_code IS NOT NULL;

CREATE TABLE post (
    id UUID PRIMARY KEY,
    author_user_id UUID NOT NULL REFERENCES stog_user(id) ON DELETE CASCADE,
    request_id UUID NOT NULL,
    input_sha256 BYTEA NOT NULL CHECK (octet_length(input_sha256) = 32),
    kind VARCHAR(10) NOT NULL CHECK (kind IN ('DAILY','TRIP','GENERAL')),
    caption VARCHAR(2000) NULL CHECK (caption IS NULL OR character_length(caption) BETWEEN 1 AND 2000),
    place_id UUID NULL REFERENCES place(id) ON DELETE SET NULL,
    trip_id UUID NULL REFERENCES trip(id) ON DELETE SET NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT post_request UNIQUE (author_user_id, request_id),
    CONSTRAINT post_trip_only_for_trip_kind CHECK (kind = 'TRIP' OR trip_id IS NULL)
);
CREATE INDEX post_feed_idx ON post(created_at DESC, id DESC);
CREATE INDEX post_author_idx ON post(author_user_id, created_at DESC, id DESC);

-- A photo is either one of the author's records (shown only while it stays PUBLIC) or an uploaded gallery image.
CREATE TABLE post_photo (
    post_id UUID NOT NULL REFERENCES post(id) ON DELETE CASCADE,
    photo_index SMALLINT NOT NULL CHECK (photo_index BETWEEN 0 AND 9),
    record_id UUID NULL REFERENCES record_entry(id) ON DELETE CASCADE,
    storage_key UUID NULL UNIQUE,
    byte_size BIGINT NULL CHECK (byte_size IS NULL OR byte_size BETWEEN 1 AND 4194304),
    thumbnail_byte_size BIGINT NULL CHECK (thumbnail_byte_size IS NULL OR thumbnail_byte_size BETWEEN 1 AND 524288),
    width INTEGER NULL CHECK (width IS NULL OR width BETWEEN 1 AND 2048),
    height INTEGER NULL CHECK (height IS NULL OR height BETWEEN 1 AND 2048),
    PRIMARY KEY (post_id, photo_index),
    CONSTRAINT post_photo_one_source CHECK ((record_id IS NULL) <> (storage_key IS NULL)),
    CONSTRAINT post_photo_upload_complete CHECK (
        (storage_key IS NULL) = (byte_size IS NULL) AND (storage_key IS NULL) = (thumbnail_byte_size IS NULL)
        AND (storage_key IS NULL) = (width IS NULL) AND (storage_key IS NULL) = (height IS NULL)
    )
);
CREATE INDEX post_photo_record_idx ON post_photo(record_id) WHERE record_id IS NOT NULL;

CREATE TABLE post_like (
    post_id UUID NOT NULL REFERENCES post(id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES stog_user(id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (post_id, user_id)
);
CREATE INDEX post_like_user_idx ON post_like(user_id, created_at DESC, post_id DESC);

CREATE TABLE post_comment (
    id UUID PRIMARY KEY,
    post_id UUID NOT NULL REFERENCES post(id) ON DELETE CASCADE,
    author_user_id UUID NOT NULL REFERENCES stog_user(id) ON DELETE CASCADE,
    request_id UUID NOT NULL,
    body VARCHAR(500) NOT NULL CHECK (character_length(body) BETWEEN 1 AND 500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT post_comment_request UNIQUE (author_user_id, request_id)
);
CREATE INDEX post_comment_post_idx ON post_comment(post_id, created_at, id);

CREATE TABLE notification (
    id UUID PRIMARY KEY,
    recipient_user_id UUID NOT NULL REFERENCES stog_user(id) ON DELETE CASCADE,
    actor_user_id UUID NOT NULL REFERENCES stog_user(id) ON DELETE CASCADE,
    type VARCHAR(24) NOT NULL CHECK (type IN ('POST_LIKED','POST_COMMENTED','TRIP_MEMBER_JOINED')),
    post_id UUID NULL REFERENCES post(id) ON DELETE CASCADE,
    comment_id UUID NULL REFERENCES post_comment(id) ON DELETE CASCADE,
    comment_preview VARCHAR(100) NULL,
    trip_id UUID NULL REFERENCES trip(id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    read_at TIMESTAMPTZ NULL,
    CONSTRAINT notification_not_self CHECK (recipient_user_id <> actor_user_id),
    CONSTRAINT notification_target CHECK (
        (type = 'POST_LIKED' AND post_id IS NOT NULL AND comment_id IS NULL AND comment_preview IS NULL AND trip_id IS NULL)
        OR (type = 'POST_COMMENTED' AND post_id IS NOT NULL AND comment_id IS NOT NULL AND comment_preview IS NOT NULL AND trip_id IS NULL)
        OR (type = 'TRIP_MEMBER_JOINED' AND trip_id IS NOT NULL AND post_id IS NULL AND comment_id IS NULL AND comment_preview IS NULL)
    ),
    CONSTRAINT notification_read_order CHECK (read_at IS NULL OR read_at >= created_at)
);
CREATE INDEX notification_recipient_idx ON notification(recipient_user_id, created_at DESC, id DESC);
CREATE INDEX notification_unread_idx ON notification(recipient_user_id) WHERE read_at IS NULL;
CREATE UNIQUE INDEX notification_one_like_idx ON notification(recipient_user_id, actor_user_id, post_id) WHERE type = 'POST_LIKED';
