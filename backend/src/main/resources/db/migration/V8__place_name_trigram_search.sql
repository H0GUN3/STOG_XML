-- R3c ranked name search. Requires the already installed public.pg_trgm; no extension is created here.
CREATE INDEX place_normalized_name_trgm_idx ON place USING gin (normalized_name public.gin_trgm_ops)
    WHERE normalized_name IS NOT NULL;
