package proov.domain.verification.dto.projection

import com.querydsl.core.annotations.QueryProjection
import java.time.Instant
import java.time.LocalDate

data class VerificationDetailProjection @QueryProjection constructor(
    val verificationId: String,
    val promiseId: String,
    val promiseTitle: String,
    val groupId: String,
    val groupName: String,
    val ownerId: String,
    val ownerNickname: String,
    val content: String?,
    val recordedAtUtc: Instant,
    val authorLocalDate: LocalDate,
    val cheered: Boolean,
    val cheers: List<VerificationCheerCountProjection>,
)
