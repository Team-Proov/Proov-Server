-- 엔티티 매핑에서 생성한 초기 로그인 스키마입니다.
-- 기존 DB도 회원 행을 유지한 채 로그인 시도 테이블을 추가합니다.

create table if not exists login_challenges (
        created_at timestamp(6) with time zone not null,
        expires_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        used_at timestamp(6) with time zone,
        provider varchar(10) not null check ((provider in ('APPLE','KAKAO','GOOGLE'))),
        id varchar(13) not null,
        login_token_hash varchar(64) not null unique,
        nonce_hash varchar(64) not null,
        primary key (id)
    );

    comment on column login_challenges.created_at is
        '생성 일시';

    comment on column login_challenges.expires_at is
        '로그인 시도 만료 일시';

    comment on column login_challenges.updated_at is
        '수정 일시';

    comment on column login_challenges.used_at is
        '로그인 시도 사용 일시';

    comment on column login_challenges.provider is
        '소셜 로그인 제공자';

    comment on column login_challenges.id is
        '로그인 시도 IDX';

    comment on column login_challenges.login_token_hash is
        '로그인 시도 토큰 해시';

    comment on column login_challenges.nonce_hash is
        'OIDC nonce 해시';

    create table if not exists users (
        created_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        social_provider varchar(10) not null check ((social_provider in ('APPLE','KAKAO','GOOGLE'))),
        id varchar(13) not null,
        social_id varchar(255) not null,
        primary key (id),
        constraint uk_users_social_account unique (social_provider, social_id)
    );

    comment on column users.created_at is
        '생성 일시';

    comment on column users.updated_at is
        '수정 일시';

    comment on column users.social_provider is
        '소셜 로그인 제공자';

    comment on column users.id is
        '회원 IDX';

    comment on column users.social_id is
        '소셜 계정 식별자';

    create index if not exists IDXeavpjmyvuapwm7b8n65c4xw4a
       on login_challenges (expires_at);

