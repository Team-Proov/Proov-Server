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
    val recordedAt: Instant,
    val verificationDate: LocalDate,
    val cheers: List<VerificationCheerCountProjection>,
) {
    val cheered: Boolean
        get() = cheers.any { it.viewerCount > 0 }
}
