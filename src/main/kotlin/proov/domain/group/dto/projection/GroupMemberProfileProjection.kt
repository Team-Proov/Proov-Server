package proov.domain.group.dto.projection

import com.querydsl.core.annotations.QueryProjection
import proov.domain.group.enums.GroupMemberRole

// 멤버 관리 화면에 표시할 현재 참여 한 건이다. 회원 ID가 아닌 모임 참여 ID로 멤버를 가리킨다.
data class GroupMemberProfileProjection @QueryProjection constructor(
    val groupMemberId: String,
    val memberNickname: String,
    val memberRole: GroupMemberRole,
)
