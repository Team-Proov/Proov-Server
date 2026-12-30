package proov.domain.group.dto.projection

import com.querydsl.core.annotations.QueryProjection

// 회원이 지금 참여 중인 모임을 진행 중과 종료로 나눠 센 수다. 모임 목록의 두 탭에 표시한다.
data class JoinedGroupCountsProjection @QueryProjection constructor(
    val ongoingGroupCount: Long,
    val endedGroupCount: Long,
)
