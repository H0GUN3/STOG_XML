-- Google and Naver join Kakao as sign-in providers. Each provider keeps its own subject format; one identity still maps to one account.
ALTER TABLE auth_identity
    DROP CONSTRAINT auth_identity_provider_valid,
    DROP CONSTRAINT auth_identity_subject_canonical,
    ALTER COLUMN subject TYPE VARCHAR(64),
    ADD CONSTRAINT auth_identity_provider_valid CHECK (provider IN ('KAKAO','GOOGLE','NAVER')),
    ADD CONSTRAINT auth_identity_subject_canonical CHECK (
        (provider = 'KAKAO' AND subject ~ '^[1-9][0-9]{0,31}$')
        OR (provider = 'GOOGLE' AND subject ~ '^[0-9]{1,64}$')
        OR (provider = 'NAVER' AND subject ~ '^[A-Za-z0-9_-]{1,64}$'));

ALTER TABLE auth_login_exchange
    DROP CONSTRAINT auth_exchange_provider_valid,
    DROP CONSTRAINT auth_exchange_subject_canonical,
    ALTER COLUMN subject TYPE VARCHAR(64),
    ADD CONSTRAINT auth_exchange_provider_valid CHECK (provider IN ('KAKAO','GOOGLE','NAVER')),
    ADD CONSTRAINT auth_exchange_subject_canonical CHECK (
        (provider = 'KAKAO' AND subject ~ '^[1-9][0-9]{0,31}$')
        OR (provider = 'GOOGLE' AND subject ~ '^[0-9]{1,64}$')
        OR (provider = 'NAVER' AND subject ~ '^[A-Za-z0-9_-]{1,64}$'));
