ALTER TABLE trip_invitation DROP CONSTRAINT trip_invitation_expiry_exact;
-- Rows issued before 2026-12-07 keep their 10-minute expiry.
ALTER TABLE trip_invitation ADD CONSTRAINT trip_invitation_expiry_exact
    CHECK (expires_at = issued_at + INTERVAL '24 hours' OR expires_at = issued_at + INTERVAL '10 minutes');
DROP INDEX trip_invitation_one_unrevoked_idx;
