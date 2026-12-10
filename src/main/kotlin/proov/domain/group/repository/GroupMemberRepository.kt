package proov.domain.group.repository

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import proov.domain.group.dto.response.GroupLeavePreviewResponse
import proov.domain.group.entity.GroupMember

interface GroupMemberRepository : JpaRepository<GroupMember, String> {
    fun findByGroupIdAndUserId(
        groupId: String,
        userId: String,
    ): GroupMember?

    fun findByGroupIdAndId(
        groupId: String,
        id: String,
    ): GroupMember?

    // 내보낸 참여 행은 soft delete되어 일반 조회에서 제외되므로 기존 초대 코드의 재가입 금지는 SQL로 확인한다.
    @Query(
        value = """
            select exists (
                select 1 from group_members
                where group_id = :groupId and user_id = :userId and expelled
            )
        """,
        nativeQuery = true,
    )
    fun hasExpelledMember(
        groupId: String,
        userId: String,
    ): Boolean

    // 내보낸 이유와 삭제 시각을 한 번에 남긴다. 활성 참여의 유니크 제약도 이 갱신에서 해제된다.
    @Modifying
    @Query(
        value = """
            update group_members set expelled = true, deleted_at = statement_timestamp(), updated_at = statement_timestamp()
            where id = :memberId and deleted_at is null
        """,
        nativeQuery = true,
    )
    fun expelMember(
        memberId: String,
    ): Int

    // 공약 수정과 인증은 공약을 먼저 잠글 수 있다. 모임을 잠근 채 그 공약을 기다리지 않고,
    // 모든 대상 행의 잠금을 얻었을 때만 삭제한다. 잠긴 행을 건너뛴 채 일부만 삭제하지 않는다.
    @Query(
        value = """
            with candidates as materialized (
                select id from promises where group_member_id = :memberId and deleted_at is null
            ), locked as materialized (
                select p.id from promises p join candidates c on c.id = p.id
                order by p.id for update of p skip locked
            )
            select (select count(*) from candidates) = (select count(*) from locked)
        """,
        nativeQuery = true,
    )
    fun lockAllMemberPromises(
        memberId: String,
    ): Boolean

    // 참여가 끝난 회원의 공약과 인증을 같은 트랜잭션에서 숨긴다. 공약 버전도 올려 동시 수정을 막는다.
    @Modifying
    @Query(
        value = """
            with removed_promises as (
                update promises set deleted_at = statement_timestamp(), updated_at = statement_timestamp(), version = version + 1
                where group_member_id = :memberId and deleted_at is null
                returning id
            )
            update verifications set deleted_at = statement_timestamp(), updated_at = statement_timestamp()
            where promise_id in (select id from removed_promises) and deleted_at is null
        """,
        nativeQuery = true,
    )
    fun deleteMemberRecords(
        memberId: String,
    ): Int

    // 한 스냅샷에서 각각 집계해 인증과 응원을 조인할 때 생기는 중복을 피한다.
    @Query(
        value = """
            with owned as (
                select id from promises where group_member_id = :memberId and deleted_at is null
            )
            select (select count(*) from owned),
                   (select count(*) from verifications where promise_id in (select id from owned) and deleted_at is null),
                   (select count(*) from cheers c
                    join promises p on p.id = c.promise_id
                    join group_members m on m.id = p.group_member_id
                    where c.sender_user_id = :userId and m.group_id = :groupId and c.deleted_at is null)
        """,
        nativeQuery = true,
    )
    fun countLeaveRecords(
        groupId: String,
        memberId: String,
        userId: String,
    ): GroupLeavePreviewResponse

    // 응원의 수신 대상이 속한 모임으로 범위를 좁혀 같은 회원이 다른 모임에 보낸 응원은 보존한다.
    @Modifying
    @Query(
        value = """
            update cheers c set deleted_at = statement_timestamp(), updated_at = statement_timestamp()
            from promises p join group_members m on m.id = p.group_member_id
            where p.id = c.promise_id and m.group_id = :groupId and c.sender_user_id = :userId
              and c.deleted_at is null
        """,
        nativeQuery = true,
    )
    fun deleteSentCheers(
        groupId: String,
        userId: String,
    ): Int

    fun countByGroupId(
        groupId: String,
    ): Long

    fun findByUserIdOrderByGroupId(
        userId: String,
    ): List<GroupMember>
}
