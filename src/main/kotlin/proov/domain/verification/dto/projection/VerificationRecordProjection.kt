package proov.domain.verification.dto.projection

import com.querydsl.core.annotations.QueryProjection
import java.time.Instant
import java.time.LocalDate

data class VerificationRecordProjection @QueryProjection constructor(
    val verificationId: String,
    val promiseId: String,
    val content: String?,
    val recordedAt: Instant,
    val verificationDate: LocalDate,
    val cheers: List<VerificationCheerProjection>,
)
