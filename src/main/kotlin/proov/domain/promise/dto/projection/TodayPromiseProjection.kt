package proov.domain.promise.dto.projection

import com.querydsl.core.annotations.QueryProjection

// 오늘 진행하는 공약 하나와 그 모임, 오늘 더 인증하지 않아도 되는지 여부다.
data class TodayPromiseProjection @QueryProjection constructor(
    val promiseId: String,
    val promiseTitle: String,
    val groupId: String,
    val groupName: String,
    val isCompleted: Boolean,
)
