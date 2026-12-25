package proov.domain.group.repository

import org.springframework.data.jpa.repository.JpaRepository
import proov.domain.group.entity.GroupMember

interface GroupMemberRepository : JpaRepository<GroupMember, String> {
    fun existsByGroupIdAndUserId(
        groupId: String,
        userId: String,
    ): Boolean

    fun findByGroupIdAndUserId(
        groupId: String,
        userId: String,
    ): GroupMember?

    fun findByIdAndGroupId(
        groupMemberId: String,
        groupId: String,
    ): GroupMember?

    fun countByGroupId(
        groupId: String,
    ): Long
}
