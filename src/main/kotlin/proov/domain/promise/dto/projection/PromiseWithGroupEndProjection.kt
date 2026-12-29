package proov.domain.promise.dto.projection

import com.querydsl.core.annotations.QueryProjection
import proov.domain.promise.entity.Promise
import java.time.Instant

// 공약과 그 모임의 종료 시각이다. 진행 중인 모임이면 종료 시각이 null이다.
data class PromiseWithGroupEndProjection @QueryProjection constructor(
    val promise: Promise,
    val groupEndedAt: Instant?,
)
