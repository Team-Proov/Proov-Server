package proov.domain.verification.dto.response

import java.time.Instant
import java.time.LocalDate

data class VerificationCreatedResponse(
    val verificationId: String,

    val promiseId: String,

    val verifiedAt: Instant,

    val verifiedOn: LocalDate,
)

data class VerificationRecordResponse(
    val verificationId: String,

    val promiseId: String,

    val promiseTitle: String,

    val groupId: String,

    val groupName: String,

    val content: String,

    val verifiedAt: Instant,

    val verifiedOn: LocalDate,
)

data class VerificationPageResponse(
    val records: List<VerificationRecordResponse>,

    val nextCursor: String?,
)
