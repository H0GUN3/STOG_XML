-- PLACE-DATA-001 TourAPI stage: attraction category and one representative image per place.
-- Image files are not stored; only the source URLs, license code, and check time.
ALTER TABLE place
    DROP CONSTRAINT place_stog_category_code,
    ADD CONSTRAINT place_stog_category_code CHECK (stog_category IS NULL OR stog_category IN
        ('FOOD','CAFE','BAR','STAY','CULTURE','ACTIVITY','SHOPPING','CONVENIENCE','ATTRACTION'));

CREATE TABLE place_image (
    place_id UUID PRIMARY KEY REFERENCES place(id) ON DELETE CASCADE,
    original_url VARCHAR(500) NOT NULL,
    thumbnail_url VARCHAR(500) NULL,
    source VARCHAR(32) NOT NULL,
    license_code VARCHAR(20) NULL,
    checked_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT place_image_https CHECK (
        original_url LIKE 'https://%' AND (thumbnail_url IS NULL OR thumbnail_url LIKE 'https://%')),
    CONSTRAINT place_image_text_nonblank CHECK (
        character_length(source) >= 1 AND (license_code IS NULL OR character_length(license_code) >= 1))
);
