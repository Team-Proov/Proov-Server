package proov.domain.group.repository

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import proov.domain.group.entity.Group
import proov.domain.group.enums.GroupMemberRole
import java.time.Instant

interface GroupRepository : JpaRepository<Group, String>, GroupRepositoryCustom {
    fun findByInviteCode(
        inviteCode: String,
    ): Group?

    // 입력 코드로 모임을 찾아 입장 전 화면에 필요한 정보를 한 번에 읽는다.
    @Query(
        """
            select g as targetGroup,
                   max(owner.nickname) as ownerNickname,
                   count(membership.id) as memberCount,
                   count(membership.id) filter (where membership.userId = :userId) > 0 as joined
            from Group g
            left join GroupMember membership on membership.groupId = g.id
            left join User owner on membership.role = :ownerRole and owner.id = membership.userId
            where g.inviteCode = :inviteCode
            group by g.id
        """,
    )
    fun findInviteCodeInfoByCode(
        inviteCode: String,
        userId: String,
        ownerRole: GroupMemberRole,
    ): InviteCodeInfo?

    // 잠근 모임의 현재 인원과 카드 정보를 읽어 입장 가능 여부와 만석 응답을 함께 결정한다.
    @Query(
        """
            select g as targetGroup,
                   max(owner.nickname) as ownerNickname,
                   count(membership.id) as memberCount,
                   count(membership.id) filter (where membership.userId = :userId) > 0 as joined
            from Group g
            left join GroupMember membership on membership.groupId = g.id
            left join User owner on membership.role = :ownerRole and owner.id = membership.userId
            where g.id = :groupId
            group by g.id
        """,
    )
    fun findInviteCodeInfoById(
        groupId: String,
        userId: String,
        ownerRole: GroupMemberRole,
    ): InviteCodeInfo?

    // 여러 회원이 같은 모임들에서 동시에 탈퇴해도 모임 ID 순서로 잠근다. 모임마다 잠금 쿼리를 따로 보내지 않는다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
        """
            select g from Group g
            where g.id in (select m.groupId from GroupMember m where m.userId = :userId)
            order by g.id
        """,
    )
    fun findJoinedGroupsForUpdate(
        userId: String,
    ): List<Group>

    // 탈퇴 시 모임 하나마다 UPDATE를 보내지 않는다. Group.markAsEnded처럼 기존 종료 시각은 덮어쓰지 않는다.
    @Modifying
    @Query(
        """
            update Group g set g.endedAt = :withdrawnAt, g.updatedAt = :withdrawnAt
            where g.id in :groupIds and g.endedAt is null
        """,
    )
    fun endOwnedGroupsOnWithdrawal(
        groupIds: List<String>,
        withdrawnAt: Instant,
    )

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun findLockedById(
        groupId: String,
    ): Group?

    // 공유 잠금(FOR SHARE)이다. 잠근 트랜잭션끼리는 함께 진행하고, 모임을 쓰기 잠금하는 변경과만 서로 기다린다.
    @Lock(LockModeType.PESSIMISTIC_READ)
    fun findSharedById(
        groupId: String,
    ): Group?
}

interface InviteCodeInfo {
    val targetGroup: Group
    val ownerNickname: String?
    val memberCount: Long
    val joined: Boolean
}
