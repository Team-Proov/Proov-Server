package proov.domain.group.repository

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import proov.domain.group.entity.Group
import proov.domain.group.enums.GroupMemberRole

interface GroupRepository : JpaRepository<Group, String> {
    // 초대 확인의 인원과 내 참여 여부를 같은 스냅샷에서 집계한다.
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
    fun findInvitationPreview(
        inviteCode: String,
        userId: String,
        ownerRole: GroupMemberRole,
    ): InvitationPreview?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun findLockedByInviteCode(
        inviteCode: String,
    ): Group?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun findLockedById(
        groupId: String,
    ): Group?
}

interface InvitationPreview {
    val targetGroup: Group
    val ownerNickname: String?
    val memberCount: Long
    val joined: Boolean
}
