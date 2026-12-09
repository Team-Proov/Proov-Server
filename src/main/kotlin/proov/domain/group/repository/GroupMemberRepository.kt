package proov.domain.group.repository

import org.springframework.data.jpa.repository.JpaRepository
import proov.domain.group.entity.GroupMember

interface GroupMemberRepository : JpaRepository<GroupMember, String> {
    fun findByGroupIdAndUserId(
        groupId: String,
        userId: String,
    ): GroupMember?

    fun countByGroupId(
        groupId: String,
    ): Long

    fun findByUserIdOrderByGroupId(
        userId: String,
    ): List<GroupMember>
}
