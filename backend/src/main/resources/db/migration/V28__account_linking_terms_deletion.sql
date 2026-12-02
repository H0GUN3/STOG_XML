-- ACCOUNT-001: one account may link one identity per provider (Kakao, Google, Naver) instead of a single identity in total.
DO $$
DECLARE single_user_unique text;
BEGIN
    SELECT c.conname INTO single_user_unique
    FROM pg_constraint c
    WHERE c.conrelid = 'auth_identity'::regclass AND c.contype = 'u'
      AND c.conkey = ARRAY[(SELECT attnum FROM pg_attribute WHERE attrelid = 'auth_identity'::regclass AND attname = 'user_id')];
    IF single_user_unique IS NOT NULL THEN
        EXECUTE format('ALTER TABLE auth_identity DROP CONSTRAINT %I', single_user_unique);
    END IF;
END $$;
ALTER TABLE auth_identity ADD CONSTRAINT auth_identity_one_per_provider UNIQUE (user_id, provider);

-- Terms agreement (version and time) and account deletion. A deleted account keeps only its anonymous row so shared trip
-- history that references it stays intact; personal data is removed by the deletion service.
ALTER TABLE stog_user
    ADD COLUMN terms_version VARCHAR(16) NULL,
    ADD COLUMN terms_agreed_at TIMESTAMPTZ NULL,
    ADD COLUMN deleted_at TIMESTAMPTZ NULL,
    ADD CONSTRAINT stog_user_terms_pair CHECK ((terms_version IS NULL) = (terms_agreed_at IS NULL));
