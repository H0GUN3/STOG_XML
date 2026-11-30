-- SOCIAL-002: caption edits, post reports, user blocks and follows, and the USER_FOLLOWED notification.
ALTER TABLE post
    ADD COLUMN edited_at TIMESTAMPTZ NULL,
    ADD CONSTRAINT post_edited_after_created CHECK (edited_at IS NULL OR edited_at >= created_at);

CREATE TABLE user_follow (
    follower_user_id UUID NOT NULL REFERENCES stog_user(id) ON DELETE CASCADE,
    followee_user_id UUID NOT NULL REFERENCES stog_user(id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (follower_user_id, followee_user_id),
    CONSTRAINT user_follow_not_self CHECK (follower_user_id <> followee_user_id)
);
CREATE INDEX user_follow_followee_idx ON user_follow(followee_user_id);

-- Either direction of a block hides both users from each other; the pair is looked up in both directions.
CREATE TABLE user_block (
    blocker_user_id UUID NOT NULL REFERENCES stog_user(id) ON DELETE CASCADE,
    blocked_user_id UUID NOT NULL REFERENCES stog_user(id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (blocker_user_id, blocked_user_id),
    CONSTRAINT user_block_not_self CHECK (blocker_user_id <> blocked_user_id)
);
CREATE INDEX user_block_blocked_idx ON user_block(blocked_user_id);

-- Reports stay for later moderation; the first report of a user for a post is kept.
CREATE TABLE post_report (
    id UUID PRIMARY KEY,
    post_id UUID NOT NULL REFERENCES post(id) ON DELETE CASCADE,
    reporter_user_id UUID NOT NULL REFERENCES stog_user(id) ON DELETE CASCADE,
    reason VARCHAR(16) NOT NULL CHECK (reason IN ('SPAM','ABUSE','INAPPROPRIATE','OTHER')),
    detail VARCHAR(500) NULL CHECK (detail IS NULL OR character_length(detail) BETWEEN 1 AND 500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT post_report_once UNIQUE (post_id, reporter_user_id)
);
CREATE INDEX post_report_reporter_idx ON post_report(reporter_user_id);

-- V15 declared the type check inline, so PostgreSQL named it notification_type_check.
ALTER TABLE notification
    DROP CONSTRAINT notification_type_check,
    ADD CONSTRAINT notification_type_check CHECK (type IN ('POST_LIKED','POST_COMMENTED','TRIP_MEMBER_JOINED','USER_FOLLOWED')),
    DROP CONSTRAINT notification_target,
    ADD CONSTRAINT notification_target CHECK (
        (type = 'POST_LIKED' AND post_id IS NOT NULL AND comment_id IS NULL AND comment_preview IS NULL AND trip_id IS NULL)
        OR (type = 'POST_COMMENTED' AND post_id IS NOT NULL AND comment_id IS NOT NULL AND comment_preview IS NOT NULL AND trip_id IS NULL)
        OR (type = 'TRIP_MEMBER_JOINED' AND trip_id IS NOT NULL AND post_id IS NULL AND comment_id IS NULL AND comment_preview IS NULL)
        OR (type = 'USER_FOLLOWED' AND post_id IS NULL AND comment_id IS NULL AND comment_preview IS NULL AND trip_id IS NULL)
    );
CREATE UNIQUE INDEX notification_one_follow_idx ON notification(recipient_user_id, actor_user_id) WHERE type = 'USER_FOLLOWED';
