-- 기존 개발 DB를 새 엔티티 이름에 맞춘다. 신규 DB에는 실행하지 않는다.
-- 행을 삭제하거나 테이블을 다시 만들지 않으며, 실패하면 전체 이름 변경이 롤백된다.
BEGIN;
SET LOCAL lock_timeout = '5s';
ALTER TABLE public.rooms RENAME TO groups;
ALTER TABLE public.room_members RENAME TO group_members;
ALTER TABLE public.pledges RENAME TO promises;
ALTER TABLE public.group_members RENAME COLUMN room_id TO group_id;
ALTER TABLE public.promises RENAME COLUMN room_member_id TO group_member_id;
ALTER TABLE public.verifications RENAME COLUMN pledge_id TO promise_id;
ALTER TABLE public.cheers RENAME COLUMN pledge_id TO promise_id;
-- 초대 코드 충돌을 판별하는 API와 유니크 제약 이름도 맞춘다.
DO $$
DECLARE
    previous_name text;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = 'public.groups'::regclass AND conname = 'uk_groups_invite_code') THEN
        SELECT conname INTO previous_name
        FROM pg_constraint
        WHERE conrelid = 'public.groups'::regclass AND contype = 'u' AND pg_get_constraintdef(oid) = 'UNIQUE (invite_code)'
        LIMIT 1;
        IF previous_name IS NOT NULL THEN
            EXECUTE format('ALTER TABLE public.groups RENAME CONSTRAINT %I TO uk_groups_invite_code', previous_name);
        END IF;
    END IF;
END $$;
COMMIT;
