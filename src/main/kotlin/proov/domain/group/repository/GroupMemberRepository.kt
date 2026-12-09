package proov.domain.group.repository

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import proov.domain.group.entity.GroupMember
import proov.domain.group.enums.GroupMemberRole

interface GroupMemberRepository : JpaRepository<GroupMember, String> {
    // 물리 FK나 엔티티 연관관계 없이 한 번의 조인으로 미리보기에 필요한 모임장 닉네임만 가져온다.
    @Query("select memberUser.nickname from GroupMember membership join User memberUser on memberUser.id = membership.userId where membership.groupId = :groupId and membership.role = :role")
    fun findNicknameByGroupIdAndRole(
        groupId: String,
        role: GroupMemberRole,
    ): String?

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
