package proov.domain.verification.dto.projection

import com.querydsl.core.annotations.QueryProjection

data class VerificationCountsProjection @QueryProjection constructor(
    val verificationCount: Long,
    val todayVerificationCount: Long,
)
