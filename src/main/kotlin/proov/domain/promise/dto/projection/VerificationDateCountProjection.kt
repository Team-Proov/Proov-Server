package proov.domain.promise.dto.projection

import com.querydsl.core.annotations.QueryProjection
import java.time.LocalDate

data class VerificationDateCountProjection @QueryProjection constructor(
    val verificationDate: LocalDate,
    val verificationCount: Long,
)
