package proov.domain.group.dto.projection

import com.querydsl.core.annotations.QueryProjection
import proov.domain.group.enums.GroupMemberRole
import java.time.Instant

// 회원이 현재 참여 중인 모임 한 건과 그 회원의 참여 정보다. 모임장 참여가 남아 있지 않은 모임은 모임장 닉네임만 null이다.
data class JoinedGroupSummaryProjection @QueryProjection constructor(
    val groupId: String,
    val groupName: String,
    val maxMemberCount: Int,
    val endedAt: Instant?,
    val myGroupMemberId: String,
    val myRole: GroupMemberRole,
    val ownerNickname: String?,
    val currentMemberCount: Long,
)
