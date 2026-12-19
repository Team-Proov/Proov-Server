package proov.domain.group.dto.projection

import com.querydsl.core.annotations.QueryProjection

// 모임 화면의 공약 카드에 필요한 달성 정보와 조회한 회원의 오늘 응원 여부다.
data class GroupPromiseCardProjection @QueryProjection constructor(
    val achievement: GroupPromiseAchievementProjection,
    val cheeredToday: Boolean,
)
