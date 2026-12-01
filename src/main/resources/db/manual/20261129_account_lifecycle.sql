-- 기존 PR #4의 users 테이블에 적용한다. 운영 데이터에 자동 baseline·초기화를 실행하지 않는다.
BEGIN;

ALTER TABLE users ALTER COLUMN id TYPE varchar(13);
ALTER TABLE users ALTER COLUMN social_id DROP NOT NULL;
ALTER TABLE users ADD COLUMN IF NOT EXISTS nickname varchar(120);
ALTER TABLE users ADD COLUMN IF NOT EXISTS nickname_key varchar(512);
ALTER TABLE users ADD COLUMN IF NOT EXISTS signup_token_hash varchar(64);
ALTER TABLE users ADD COLUMN IF NOT EXISTS deleted_at timestamptz;

-- 기존 수동 테스트 회원도 서로 충돌하지 않는 닉네임을 가지도록 전환한다.
UPDATE users
SET nickname = '회원' || id,
    nickname_key = lower('회원' || id)
WHERE nickname IS NULL;
ALTER TABLE users ALTER COLUMN nickname SET NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uk_users_nickname ON users (nickname_key);
CREATE UNIQUE INDEX IF NOT EXISTS uk_users_signup_token ON users (signup_token_hash);

CREATE TABLE IF NOT EXISTS refresh_tokens (
    id varchar(13) PRIMARY KEY,
    user_id varchar(13) NOT NULL,
    family_id varchar(13) NOT NULL,
    token_hash varchar(64) NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL,
    used_at timestamptz,
    revoked_at timestamptz,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL
);
-- 초기 Refresh Token 테이블이 이미 있는 환경도 행을 보존하면서 세션 관리 컬럼을 보완한다.
ALTER TABLE refresh_tokens ADD COLUMN IF NOT EXISTS family_id varchar(13);
UPDATE refresh_tokens SET family_id = id WHERE family_id IS NULL;
ALTER TABLE refresh_tokens ALTER COLUMN family_id SET NOT NULL;
ALTER TABLE refresh_tokens ADD COLUMN IF NOT EXISTS used_at timestamptz;
ALTER TABLE refresh_tokens ADD COLUMN IF NOT EXISTS revoked_at timestamptz;
CREATE INDEX IF NOT EXISTS idx_refresh_family ON refresh_tokens (family_id);
CREATE INDEX IF NOT EXISTS idx_refresh_user ON refresh_tokens (user_id);

CREATE TABLE IF NOT EXISTS user_withdrawals (
    id varchar(13) PRIMARY KEY,
    user_id varchar(13) NOT NULL UNIQUE,
    reason varchar(40) NOT NULL,
    detail varchar(300),
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL
);

COMMIT;
