package proov.domain.group.repository

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import proov.domain.group.entity.Group
import proov.domain.group.enums.GroupMemberRole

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

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun findLockedById(
        groupId: String,
    ): Group?
}

interface InviteCodeInfo {
    val targetGroup: Group
    val ownerNickname: String?
    val memberCount: Long
    val joined: Boolean
}
