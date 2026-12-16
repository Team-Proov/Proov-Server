package proov.domain.verification.dto.projection

import com.querydsl.core.annotations.QueryProjection
import proov.domain.cheer.enums.CheerType

data class VerificationCheerProjection @QueryProjection constructor(
    val cheerType: CheerType?,
    val count: Long,
)
