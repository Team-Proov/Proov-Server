package proov.domain.promise.dto.projection

import com.querydsl.core.annotations.QueryProjection
import proov.domain.promise.entity.Promise
import java.time.Instant
import java.time.ZoneId

// 공약과 그 공약이 있는 모임, 공약을 만든 회원의 정보를 한 번에 읽는다.
data class PromiseSummaryProjection @QueryProjection constructor(
    val promise: Promise,
    val groupId: String,
    val groupName: String,
    val groupEndedAt: Instant?,
    val authorUserId: String,
    val authorTimeZone: ZoneId?,
)
