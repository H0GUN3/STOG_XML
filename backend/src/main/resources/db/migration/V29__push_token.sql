-- PUSH-001: FCM registration tokens. A token belongs to the session that registered it, so a push reaches a device only while
-- that sign-in is still live: logout, expiry and account deletion stop delivery without a separate cleanup call from the device.
CREATE TABLE push_token (
    token TEXT PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES stog_user(id) ON DELETE CASCADE,
    session_id UUID NOT NULL REFERENCES auth_session(id) ON DELETE CASCADE,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT push_token_length CHECK (length(token) BETWEEN 1 AND 4096)
);
CREATE INDEX push_token_user_idx ON push_token(user_id);
CREATE INDEX push_token_session_idx ON push_token(session_id);
