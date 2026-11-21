-- PLACE-DATA-001 4d. Additive place enrichment for SEMAS 20260930 loading.
-- Requires the already installed public.postgis; no extension is created here.
ALTER TABLE place
    ADD COLUMN branch_name VARCHAR(200) NULL,
    ADD COLUMN source_category_code VARCHAR(20) NULL,
    ADD COLUMN stog_category VARCHAR(32) NULL,
    ADD COLUMN sido_code VARCHAR(10) NULL,
    ADD COLUMN sigungu_code VARCHAR(10) NULL,
    ADD COLUMN sigungu_name VARCHAR(100) NULL,
    ADD COLUMN source_snapshot VARCHAR(20) NULL,
    ADD COLUMN location public.geography(Point,4326) GENERATED ALWAYS AS (
        CASE WHEN longitude IS NULL OR latitude IS NULL THEN NULL
        ELSE public.ST_SetSRID(public.ST_MakePoint(longitude::double precision, latitude::double precision), 4326)::public.geography
        END
    ) STORED,
    ADD CONSTRAINT place_stog_category_code CHECK (stog_category IS NULL OR stog_category IN
        ('FOOD','CAFE','BAR','STAY','CULTURE','ACTIVITY','SHOPPING','CONVENIENCE')),
    ADD CONSTRAINT place_enrichment_text_nonblank CHECK (
        (branch_name IS NULL OR character_length(branch_name) >= 1) AND
        (source_category_code IS NULL OR character_length(source_category_code) >= 1) AND
        (sido_code IS NULL OR character_length(sido_code) >= 1) AND
        (sigungu_code IS NULL OR character_length(sigungu_code) >= 1) AND
        (sigungu_name IS NULL OR character_length(sigungu_name) >= 1) AND
        (source_snapshot IS NULL OR character_length(source_snapshot) >= 1)
    );

CREATE INDEX place_location_gist_idx ON place USING gist (location) WHERE location IS NOT NULL;
CREATE INDEX place_stog_category_idx ON place(stog_category) WHERE stog_category IS NOT NULL;
CREATE INDEX place_sigungu_code_idx ON place(sigungu_code) WHERE sigungu_code IS NOT NULL;
