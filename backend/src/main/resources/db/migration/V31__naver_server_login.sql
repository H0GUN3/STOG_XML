-- C1-03: Naver login runs through the server, so no app build carries the Naver client secret.
-- One row per browser round trip in progress. The callback deletes the row, so a state value works once.
-- app_challenge is the SHA-256 of a secret only the app that started the round trip holds.
CREATE TABLE auth_naver_state (
    state_hash BYTEA PRIMARY KEY,
    purpose VARCHAR(8) NOT NULL,
    app_challenge BYTEA NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT auth_naver_state_hash_valid CHECK (octet_length(state_hash) = 32),
    CONSTRAINT auth_naver_state_purpose_valid CHECK (purpose IN ('LOGIN','LINK')),
    CONSTRAINT auth_naver_state_challenge_valid CHECK (octet_length(app_challenge) = 32)
);
CREATE INDEX auth_naver_state_expires_idx ON auth_naver_state(expires_at);

-- The Naver identity the server verified, waiting for the app that started the round trip.
-- The first attempt to trade the code deletes the row, whether or not that attempt succeeds.
CREATE TABLE auth_naver_handoff (
    code_hash BYTEA PRIMARY KEY,
    purpose VARCHAR(8) NOT NULL,
    app_challenge BYTEA NOT NULL,
    subject VARCHAR(64) NOT NULL,
    nickname TEXT NULL,
    real_name TEXT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT auth_naver_handoff_hash_valid CHECK (octet_length(code_hash) = 32),
    CONSTRAINT auth_naver_handoff_purpose_valid CHECK (purpose IN ('LOGIN','LINK')),
    CONSTRAINT auth_naver_handoff_challenge_valid CHECK (octet_length(app_challenge) = 32),
    CONSTRAINT auth_naver_handoff_subject_canonical CHECK (subject ~ '^[A-Za-z0-9_-]{1,64}$')
);
CREATE INDEX auth_naver_handoff_expires_idx ON auth_naver_handoff(expires_at);
