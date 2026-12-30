package proov.domain.group.repository

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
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

    // 엔티티 조회에는 삭제되지 않은 참여만 걸리므로, 나가거나 내보내진 참여도 보도록 네이티브 쿼리를 쓴다.
    @Query(
        value = "select exists(select 1 from group_members where user_id = :userId)",
        nativeQuery = true,
    )
    fun existsIncludingDeletedByUserId(
        userId: String,
    ): Boolean
}
