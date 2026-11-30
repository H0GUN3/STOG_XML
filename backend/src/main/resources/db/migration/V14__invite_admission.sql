-- Restricted test mode: an account that signed up or logged in with a valid trip invitation is admitted.
ALTER TABLE stog_user ADD COLUMN invite_admitted_at timestamptz;
