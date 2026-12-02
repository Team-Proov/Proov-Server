-- 초기 로그인 버전의 DB를 재현한다. API 테스트 시작 시 이 데이터가 마이그레이션 후에도 남는지 확인한다.
create table users (
    id varchar(13) primary key,
    social_provider varchar(10) not null,
    social_id varchar(255) not null,
    created_at timestamptz not null,
    updated_at timestamptz not null,
    constraint uk_users_social_account unique (social_provider, social_id)
);
insert into users values ('0ABCDEFGHJKM0', 'KAKAO', 'legacy-social', now(), now());

create table refresh_tokens (
    id varchar(13) primary key,
    user_id varchar(13) not null,
    token_hash varchar(64) not null unique,
    expires_at timestamptz not null,
    created_at timestamptz not null,
    updated_at timestamptz not null
);
insert into refresh_tokens values ('0ABCDEFGHJKM1', '0ABCDEFGHJKM0', repeat('a', 64), now() + interval '30 days', now(), now());
