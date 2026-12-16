package proov.domain.verification.dto.projection

import com.querydsl.core.annotations.QueryProjection

data class VerificationCountsProjection @QueryProjection constructor(
    val totalCount: Long,
    val todayCount: Long,
)
