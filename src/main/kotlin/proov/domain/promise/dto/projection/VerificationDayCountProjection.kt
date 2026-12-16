package proov.domain.promise.dto.projection

import com.querydsl.core.annotations.QueryProjection
import java.time.LocalDate

data class VerificationDayCountProjection @QueryProjection constructor(
    val verificationDate: LocalDate,
    val count: Long,
)
