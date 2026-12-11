package proov.domain.cheer.repository

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import proov.domain.cheer.dto.response.MyPromiseCheerResponse
import proov.domain.cheer.entity.Cheer
import proov.domain.cheer.enums.CheerType
import proov.domain.group.entity.Group
import proov.domain.group.entity.GroupMember
import proov.domain.promise.entity.Promise
import proov.domain.user.entity.User
import proov.domain.verification.entity.Verification
import java.time.Instant

interface CheerRepository : JpaRepository<Cheer, String> {
    // PostgreSQL의 MATERIALIZED CTE와 FOR SHARE로 공약, 모임, 참여 행을 순서대로 잠근다.
    // 저장을 마칠 때까지 공약 이동, 모임 종료, 참여 철회가 대상 확인과 경합하지 않게 한다.
    @Query(
        value = """
            with target as materialized (
                select p.group_member_id from promises p
                where p.id = :promiseId and p.deleted_at is null for share of p
            ), open_group as materialized (
                select g.id, m.id as recipient_membership_id
                from target t join group_members m on m.id = t.group_member_id
                join groups g on g.id = m.group_id
                where m.deleted_at is null and g.deleted_at is null and g.ended_at is null for share of g
            )
            select recipient.user_id
            from open_group g
            join group_members recipient on recipient.id = g.recipient_membership_id
            join group_members sender on sender.group_id = g.id and sender.user_id = :senderId
            join users recipient_user on recipient_user.id = recipient.user_id
            join users sender_user on sender_user.id = sender.user_id
            where recipient.deleted_at is null and sender.deleted_at is null
              and recipient_user.deleted_at is null and sender_user.deleted_at is null
            for share of recipient, sender
        """,
        nativeQuery = true,
    )
    fun lockCheerRecipient(
        promiseId: String,
        senderId: String,
    ): String?

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select v from Verification v where v.id = :verificationId and v.promiseId = :promiseId")
    fun findVerificationForCheer(
        verificationId: String,
        promiseId: String,
    ): Verification?

    @Query(
        """
            select owner.userId from Promise p
            join GroupMember owner on owner.id = p.groupMemberId
            join User recipient on recipient.id = owner.userId
            join Group g on g.id = owner.groupId
            join GroupMember viewer on viewer.groupId = g.id and viewer.userId = :viewerId
            join User activeViewer on activeViewer.id = viewer.userId
            where p.id = :promiseId
        """,
    )
    fun findVisiblePromiseOwnerId(
        viewerId: String,
        promiseId: String,
    ): String?

    // 접근 가능한 공약을 기준으로 조회해 응원 이력이 없어도 한 행을 반환한다.
    // 인덱스 순서로 내가 공약에 직접 보낸 마지막 한 건만 읽고, 인증에 보낸 응원은 제외한다.
    @Query(
        """
            select new proov.domain.cheer.dto.response.MyPromiseCheerResponse(p.id, cheer.type, cheer.createdAt)
            from Promise p
            join GroupMember owner on owner.id = p.groupMemberId
            join User recipient on recipient.id = owner.userId
            join Group g on g.id = owner.groupId
            join GroupMember viewer on viewer.groupId = g.id and viewer.userId = :userId
            join User sender on sender.id = viewer.userId
            left join Cheer cheer on cheer.id = (
                select latest.id from Cheer latest
                where latest.senderUserId = :userId and latest.promiseId = :promiseId and latest.verificationId is null
                order by latest.createdAt desc, latest.id desc
                limit 1
            )
            where p.id = :promiseId
        """,
    )
    fun findMyPromiseCheer(
        userId: String,
        promiseId: String,
    ): MyPromiseCheerResponse?

    // 삭제된 대상이나 탈퇴한 발신자의 응원을 제외하고 DB에서 종류별 개수와 마지막 수신 시각만 읽는다.
    @Query(
        """
            select c.type as type, count(c) as receivedCount, max(c.createdAt) as lastReceivedAt
            from Cheer c join Promise p on p.id = c.promiseId
            join GroupMember owner on owner.id = p.groupMemberId
            join Group g on g.id = owner.groupId
            join User sender on sender.id = c.senderUserId
            left join Verification v on v.id = c.verificationId and v.promiseId = p.id
            where owner.userId = :userId and p.id = coalesce(:promiseId, p.id)
              and (c.verificationId is null or v.id is not null)
            group by c.type
        """,
    )
    fun countReceivedByType(
        userId: String,
        promiseId: String?,
    ): List<ReceivedCheerCount>
}

interface ReceivedCheerCount {
    val type: CheerType
    val receivedCount: Long
    val lastReceivedAt: Instant
}
