-- PR #5 회원 생명주기 전환 SQL 다음에 적용한다. 재실행해도 기존 행을 초기화하지 않는다.
BEGIN;

CREATE TABLE IF NOT EXISTS social_credentials (
    id varchar(13) PRIMARY KEY,
    user_id varchar(13) NOT NULL,
    client_id varchar(255) NOT NULL,
    encrypted_refresh_token varchar(8192) NOT NULL,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    CONSTRAINT uk_social_credential_client UNIQUE (user_id, client_id)
);

CREATE TABLE IF NOT EXISTS social_unlink_tasks (
    id varchar(13) PRIMARY KEY,
    provider varchar(10) NOT NULL,
    social_id varchar(255) NOT NULL,
    client_id varchar(255) NOT NULL,
    encrypted_refresh_token varchar(8192),
    next_attempt_at timestamptz NOT NULL,
    attempts integer NOT NULL DEFAULT 0,
    lease_token varchar(13),
    leased_until timestamptz,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    CONSTRAINT uk_unlink_social_account UNIQUE (provider, social_id, client_id)
);
CREATE INDEX IF NOT EXISTS idx_unlink_retry ON social_unlink_tasks (next_attempt_at);

-- validate 배포에서도 컬럼 설명이 남도록 ORM 주석과 같은 값으로 적용한다.
COMMENT ON COLUMN users.id IS '회원 ID';
COMMENT ON COLUMN users.social_provider IS '소셜 로그인 제공자';
COMMENT ON COLUMN users.social_id IS '소셜 계정 ID';
COMMENT ON COLUMN users.nickname IS '닉네임';
COMMENT ON COLUMN users.nickname_key IS '닉네임 비교 키';
COMMENT ON COLUMN users.signup_token_hash IS '사용한 가입 토큰 해시';
COMMENT ON COLUMN users.created_at IS '생성 일시';
COMMENT ON COLUMN users.updated_at IS '수정 일시';
COMMENT ON COLUMN users.deleted_at IS '삭제 일시';
COMMENT ON COLUMN refresh_tokens.id IS '재발급 토큰 ID';
COMMENT ON COLUMN refresh_tokens.user_id IS '회원 ID';
COMMENT ON COLUMN refresh_tokens.family_id IS '로그인 세션 ID';
COMMENT ON COLUMN refresh_tokens.token_hash IS '토큰 해시';
COMMENT ON COLUMN refresh_tokens.expires_at IS '토큰 만료 일시';
COMMENT ON COLUMN refresh_tokens.used_at IS '토큰 사용 일시';
COMMENT ON COLUMN refresh_tokens.revoked_at IS '토큰 폐기 일시';
COMMENT ON COLUMN refresh_tokens.created_at IS '생성 일시';
COMMENT ON COLUMN refresh_tokens.updated_at IS '수정 일시';
COMMENT ON COLUMN user_withdrawals.id IS '탈퇴 이력 ID';
COMMENT ON COLUMN user_withdrawals.user_id IS '회원 ID';
COMMENT ON COLUMN user_withdrawals.reason IS '탈퇴 사유';
COMMENT ON COLUMN user_withdrawals.detail IS '탈퇴 상세 사유';
COMMENT ON COLUMN user_withdrawals.created_at IS '생성 일시';
COMMENT ON COLUMN user_withdrawals.updated_at IS '수정 일시';
COMMENT ON COLUMN social_credentials.user_id IS '회원 ID';
COMMENT ON COLUMN social_credentials.id IS '소셜 자격증명 ID';
COMMENT ON COLUMN social_credentials.client_id IS 'Apple 클라이언트 ID';
COMMENT ON COLUMN social_credentials.encrypted_refresh_token IS '암호화한 Apple 재발급 토큰';
COMMENT ON COLUMN social_credentials.created_at IS '생성 일시';
COMMENT ON COLUMN social_credentials.updated_at IS '수정 일시';
COMMENT ON COLUMN social_unlink_tasks.id IS '연결 해제 작업 ID';
COMMENT ON COLUMN social_unlink_tasks.provider IS '소셜 로그인 제공자';
COMMENT ON COLUMN social_unlink_tasks.social_id IS '소셜 계정 ID';
COMMENT ON COLUMN social_unlink_tasks.client_id IS 'Apple 클라이언트 ID. Kakao는 빈 값';
COMMENT ON COLUMN social_unlink_tasks.encrypted_refresh_token IS '암호화한 Apple 재발급 토큰';
COMMENT ON COLUMN social_unlink_tasks.next_attempt_at IS '다음 시도 일시';
COMMENT ON COLUMN social_unlink_tasks.attempts IS '실패 횟수';
COMMENT ON COLUMN social_unlink_tasks.lease_token IS '작업 임대 ID';
COMMENT ON COLUMN social_unlink_tasks.leased_until IS '작업 임대 만료 일시';
COMMENT ON COLUMN social_unlink_tasks.created_at IS '생성 일시';
COMMENT ON COLUMN social_unlink_tasks.updated_at IS '수정 일시';

COMMIT;
