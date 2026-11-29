-- LINK-IMPORT-001: Instagram link import jobs and their place candidates. The caption itself is not stored.
CREATE TABLE place_import_job (
    id UUID PRIMARY KEY,
    owner_user_id UUID NOT NULL REFERENCES stog_user(id) ON DELETE CASCADE,
    request_id UUID NOT NULL,
    provider VARCHAR(20) NOT NULL,
    post_code VARCHAR(64) NOT NULL,
    status VARCHAR(20) NOT NULL,
    failure_code VARCHAR(40) NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    expires_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT place_import_job_request UNIQUE (owner_user_id, request_id),
    CONSTRAINT place_import_job_provider CHECK (provider IN ('INSTAGRAM')),
    CONSTRAINT place_import_job_status CHECK (status IN ('QUEUED','RUNNING','DONE','FAILED')),
    CONSTRAINT place_import_job_failure CHECK ((status = 'FAILED') = (failure_code IS NOT NULL))
);
CREATE INDEX place_import_job_owner_idx ON place_import_job(owner_user_id, status);
CREATE INDEX place_import_job_expiry_idx ON place_import_job(expires_at);

CREATE TABLE place_import_candidate (
    id UUID PRIMARY KEY,
    job_id UUID NOT NULL REFERENCES place_import_job(id) ON DELETE CASCADE,
    ordinal INT NOT NULL,
    raw_name VARCHAR(200) NULL,
    raw_address VARCHAR(300) NOT NULL,
    match_status VARCHAR(20) NOT NULL,
    place_id UUID NULL REFERENCES place(id) ON DELETE SET NULL,
    CONSTRAINT place_import_candidate_order UNIQUE (job_id, ordinal),
    CONSTRAINT place_import_candidate_status CHECK (match_status IN ('MATCHED','AMBIGUOUS','UNMATCHED'))
);
