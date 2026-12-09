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
            select g as targetGroup, max(u.nickname) filter (where m.role = :ownerRole) as ownerNickname,
                   count(m.id) as memberCount, count(m.id) filter (where m.userId = :userId) > 0 as joined
            from ProovGroup g
            left join GroupMember m on m.groupId = g.id
            left join User u on u.id = m.userId
            where g.inviteCode = :inviteCode
            group by g.id
        """,
    )
    fun findInvitationPreview(
        inviteCode: String,
        userId: String,
        ownerRole: GroupMemberRole,
    ): InvitationPreview?

    fun existsByInviteCode(
        inviteCode: String,
    ): Boolean

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select groupEntity from ProovGroup groupEntity where groupEntity.inviteCode = :inviteCode")
    fun findByInviteCodeForUpdate(
        inviteCode: String,
    ): Group?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select groupEntity from ProovGroup groupEntity where groupEntity.id = :groupId")
    fun findByIdForUpdate(
        groupId: String,
    ): Group?
}

interface InvitationPreview {
    val targetGroup: Group
    val ownerNickname: String?
    val memberCount: Long
    val joined: Boolean
}
