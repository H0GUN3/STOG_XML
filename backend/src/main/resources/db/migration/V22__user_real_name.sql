-- PROFILE-NAME-001: a user's real name, shown on their profile page; display_name stays the nickname shown everywhere else.
ALTER TABLE stog_user
    ADD COLUMN real_name VARCHAR(40) NULL,
    ADD CONSTRAINT stog_user_real_name_valid CHECK (real_name IS NULL OR character_length(real_name) BETWEEN 1 AND 40);
