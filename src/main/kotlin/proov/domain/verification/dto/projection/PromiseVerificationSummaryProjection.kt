package proov.domain.verification.dto.projection

import com.querydsl.core.annotations.QueryProjection
import java.time.Instant

data class PromiseVerificationSummaryProjection @QueryProjection constructor(
    val promiseId: String,
    val promiseTitle: String,
    val groupId: String,
    val groupName: String,
    val verificationCount: Long,
    val latestRecordedAt: Instant,
)
