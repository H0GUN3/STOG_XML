ALTER TABLE post ADD COLUMN visibility VARCHAR(10) NOT NULL DEFAULT 'PUBLIC'
    CHECK (visibility IN ('PUBLIC', 'PRIVATE'));
CREATE INDEX post_author_private_idx ON post(author_user_id, created_at DESC, id DESC) WHERE visibility = 'PRIVATE';
