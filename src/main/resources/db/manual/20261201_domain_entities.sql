-- Hibernate 엔티티 매핑에서 생성한 PostgreSQL 스키마입니다.
-- 컬럼과 인덱스 정의는 엔티티를 기준으로 생성하고 실제 DB 비교 테스트로 일치 여부를 확인합니다.
-- 앞선 두 계정 마이그레이션을 적용한 뒤 실행합니다.

BEGIN;

alter table users add column if not exists onboarding_completed boolean not null default false;

create table if not exists cheers (
        created_at timestamp(6) with time zone not null,
        deleted_at timestamp(6) with time zone,
        updated_at timestamp(6) with time zone not null,
        id varchar(13) not null,
        pledge_id varchar(13) not null,
        sender_user_id varchar(13) not null,
        verification_id varchar(13),
        type varchar(20) not null check ((type in ('GREAT_JOB','CONGRATULATIONS','KEEP_GOING','CHEER_UP'))),
        primary key (id)
    );

comment on table cheers is
        '응원';

comment on column cheers.created_at is
        '생성 일시';

comment on column cheers.deleted_at is
        '삭제 일시';

comment on column cheers.updated_at is
        '수정 일시';

comment on column cheers.id is
        '응원 IDX';

comment on column cheers.pledge_id is
        '공약 IDX';

comment on column cheers.sender_user_id is
        '보낸 회원 IDX';

comment on column cheers.verification_id is
        '인증 IDX';

comment on column cheers.type is
        '응원 종류';

create table if not exists pledges (
        daily_target_count integer not null,
        revision_count integer not null,
        weekly_target_days integer not null,
        created_at timestamp(6) with time zone not null,
        deleted_at timestamp(6) with time zone,
        ends_at timestamp(6) with time zone not null,
        starts_at timestamp(6) with time zone not null,
        updated_at timestamp(6) with time zone not null,
        version bigint not null,
        id varchar(13) not null,
        room_member_id varchar(13) not null,
        title varchar(120) not null,
        primary key (id),
        check (weekly_target_days between 1 and 7),
        check (daily_target_count > 0),
        check (starts_at < ends_at),
        check (revision_count between 0 and 3)
    );

comment on table pledges is
        '공약';

comment on column pledges.daily_target_count is
        '하루 목표 인증 횟수';

comment on column pledges.revision_count is
        '공약 수정 횟수';

comment on column pledges.weekly_target_days is
        '주간 목표 일수';

comment on column pledges.created_at is
        '생성 일시';

comment on column pledges.deleted_at is
        '삭제 일시';

comment on column pledges.ends_at is
        '공약 종료 일시';

comment on column pledges.starts_at is
        '공약 시작 일시';

comment on column pledges.updated_at is
        '수정 일시';

comment on column pledges.version is
        '공약 수정 버전';

comment on column pledges.id is
        '공약 IDX';

comment on column pledges.room_member_id is
        '모임 참여 IDX';

comment on column pledges.title is
        '공약 제목';

comment on column refresh_tokens.family_id is
        '로그인 세션 IDX';

comment on column refresh_tokens.id is
        '재발급 토큰 IDX';

comment on column refresh_tokens.user_id is
        '회원 IDX';

create table if not exists room_members (
        created_at timestamp(6) with time zone not null,
        deleted_at timestamp(6) with time zone,
        updated_at timestamp(6) with time zone not null,
        role varchar(10) not null check ((role in ('OWNER','MEMBER'))),
        id varchar(13) not null,
        room_id varchar(13) not null,
        user_id varchar(13) not null,
        primary key (id)
    );

comment on table room_members is
        '모임 참여';

comment on column room_members.created_at is
        '생성 일시';

comment on column room_members.deleted_at is
        '삭제 일시';

comment on column room_members.updated_at is
        '수정 일시';

comment on column room_members.role is
        '모임 역할';

comment on column room_members.id is
        '모임 참여 IDX';

comment on column room_members.room_id is
        '모임 IDX';

comment on column room_members.user_id is
        '회원 IDX';

create table if not exists rooms (
        capacity integer not null,
        created_at timestamp(6) with time zone not null,
        deleted_at timestamp(6) with time zone,
        ended_at timestamp(6) with time zone,
        updated_at timestamp(6) with time zone not null,
        id varchar(13) not null,
        name varchar(120) not null,
        invite_code varchar(255) not null unique,
        primary key (id),
        check (capacity between 1 and 10)
    );

comment on table rooms is
        '모임';

comment on column rooms.capacity is
        '모임 정원';

comment on column rooms.created_at is
        '생성 일시';

comment on column rooms.deleted_at is
        '삭제 일시';

comment on column rooms.ended_at is
        '모임 종료 일시';

comment on column rooms.updated_at is
        '수정 일시';

comment on column rooms.id is
        '모임 IDX';

comment on column rooms.name is
        '모임 이름';

comment on column rooms.invite_code is
        '초대 코드';

comment on column social_credentials.id is
        '소셜 자격증명 IDX';

comment on column social_credentials.user_id is
        '회원 IDX';

comment on column social_unlink_tasks.id is
        '연결 해제 작업 IDX';

comment on column user_withdrawals.id is
        '탈퇴 이력 IDX';

comment on column user_withdrawals.user_id is
        '회원 IDX';

comment on column users.onboarding_completed is
        '온보딩 완료 여부';

comment on column users.id is
        '회원 IDX';

create table if not exists verifications (
        created_at timestamp(6) with time zone not null,
        deleted_at timestamp(6) with time zone,
        updated_at timestamp(6) with time zone not null,
        verified_at timestamp(6) with time zone not null,
        id varchar(13) not null,
        pledge_id varchar(13) not null,
        content varchar(300) not null,
        primary key (id),
        check (char_length(content) between 15 and 300)
    );

comment on table verifications is
        '공약 인증';

comment on column verifications.created_at is
        '생성 일시';

comment on column verifications.deleted_at is
        '삭제 일시';

comment on column verifications.updated_at is
        '수정 일시';

comment on column verifications.verified_at is
        '인증 완료 일시';

comment on column verifications.id is
        '인증 IDX';

comment on column verifications.pledge_id is
        '공약 IDX';

comment on column verifications.content is
        '텍스트 인증 내용';

create index if not exists IDX3gkqnaqnqcat7r8e94952hb0g
       on cheers (sender_user_id, pledge_id);

create index if not exists IDXj0auc2w18t19t0dv9kwvlrl5
       on cheers (pledge_id, type, created_at desc, id desc);

create index if not exists IDXh3pl5r7jaag4jhodyip8gysoy
       on cheers (verification_id, created_at desc, id desc) WHERE verification_id IS NOT NULL;

create index if not exists IDXi7dw7p39makfr01kygyv1aqmk
       on pledges (room_member_id, created_at desc, id desc);

create unique index if not exists IDXlm61rvktce58tk4lm3eng2eay
       on room_members ((room_id), user_id) WHERE deleted_at IS NULL;

create unique index if not exists IDXtgej0q7nv79xsrloy0kemtd6i
       on room_members ((room_id)) WHERE deleted_at IS NULL AND role = 'OWNER';

create index if not exists IDXn7bc1m6l8b61wvwrxigeiogq1
       on room_members (user_id, created_at desc, id desc);

create index if not exists IDXp077jma0d89har78pwtnxjl8v
       on room_members (room_id, created_at desc, id desc);

create index if not exists IDXbqm9wtxf3lqtsf883eylc4m9i
       on verifications (pledge_id, verified_at desc, id desc);

COMMIT;
