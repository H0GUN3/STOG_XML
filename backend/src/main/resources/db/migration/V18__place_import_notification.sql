-- LINK-IMPORT-002: a finished or failed Instagram link import notifies its owner, who started it, so recipient = actor is allowed for this type.
ALTER TABLE notification ADD COLUMN import_job_id UUID NULL REFERENCES place_import_job(id) ON DELETE CASCADE;
ALTER TABLE notification
    DROP CONSTRAINT notification_type_check,
    ADD CONSTRAINT notification_type_check CHECK (type IN ('POST_LIKED','POST_COMMENTED','TRIP_MEMBER_JOINED','USER_FOLLOWED','PLACE_IMPORTED')),
    DROP CONSTRAINT notification_not_self,
    ADD CONSTRAINT notification_not_self CHECK (recipient_user_id <> actor_user_id OR type = 'PLACE_IMPORTED'),
    DROP CONSTRAINT notification_target,
    ADD CONSTRAINT notification_target CHECK (
        (type = 'POST_LIKED' AND post_id IS NOT NULL AND comment_id IS NULL AND comment_preview IS NULL AND trip_id IS NULL AND import_job_id IS NULL)
        OR (type = 'POST_COMMENTED' AND post_id IS NOT NULL AND comment_id IS NOT NULL AND comment_preview IS NOT NULL AND trip_id IS NULL AND import_job_id IS NULL)
        OR (type = 'TRIP_MEMBER_JOINED' AND trip_id IS NOT NULL AND post_id IS NULL AND comment_id IS NULL AND comment_preview IS NULL AND import_job_id IS NULL)
        OR (type = 'USER_FOLLOWED' AND post_id IS NULL AND comment_id IS NULL AND comment_preview IS NULL AND trip_id IS NULL AND import_job_id IS NULL)
        OR (type = 'PLACE_IMPORTED' AND import_job_id IS NOT NULL AND recipient_user_id = actor_user_id
            AND post_id IS NULL AND comment_id IS NULL AND comment_preview IS NULL AND trip_id IS NULL)
    );
CREATE UNIQUE INDEX notification_one_import_idx ON notification(import_job_id) WHERE type = 'PLACE_IMPORTED';
