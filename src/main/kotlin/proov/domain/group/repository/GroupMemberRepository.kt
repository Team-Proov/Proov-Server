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

    fun countByGroupId(
        groupId: String,
    ): Long

    // 나간 참여와 내보내진 참여까지 포함해 회원이 모임에 한 번이라도 들어온 적이 있는지 확인한다. 홈 온보딩의 모임 단계에서 쓴다.
    // 참여는 소프트 삭제되고 엔티티 조회에는 삭제되지 않은 행만 걸리므로, 지워진 행도 보도록 네이티브 쿼리를 쓴다.
    // 모임 종료 여부는 보지 않으며 (user_id, id DESC) 인덱스에서 회원의 행 하나만 찾으면 끝난다.
    @Query(
        value = "select exists(select 1 from group_members where user_id = :userId)",
        nativeQuery = true,
    )
    fun existsIncludingDeletedByUserId(
        userId: String,
    ): Boolean
}
