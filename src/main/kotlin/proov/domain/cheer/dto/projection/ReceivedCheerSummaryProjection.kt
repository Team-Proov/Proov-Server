package proov.domain.cheer.dto.projection

import com.querydsl.core.annotations.QueryProjection
import proov.domain.cheer.enums.CheerType
import java.time.Instant

// LEFT JOIN의 0건 행도 남겨 접근 불가와 아직 응원을 받지 않은 공약을 구분한다.
data class ReceivedCheerSummaryProjection @QueryProjection constructor(
    val cheerType: CheerType?,
    val receivedCount: Long,
    val lastReceivedAt: Instant?,
)
