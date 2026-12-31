package proov.domain.group.repository

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import proov.domain.group.entity.GroupMember
import java.time.Instant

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

    fun findAllByUserId(
        userId: String,
    ): List<GroupMember>

    // 회원과 모임 행을 잠근 뒤 호출한다. 이미 나간 참여의 삭제 시각은 유지하고 현재 참여만 한 번에 숨긴다.
    @Modifying
    @Query("update GroupMember m set m.deletedAt = :withdrawnAt, m.updatedAt = :withdrawnAt where m.userId = :userId")
    fun deleteMembershipsOnWithdrawal(
        userId: String,
        withdrawnAt: Instant,
    )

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
