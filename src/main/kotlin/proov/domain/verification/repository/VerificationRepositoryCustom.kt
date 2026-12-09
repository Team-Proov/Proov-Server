package proov.domain.verification.repository

import proov.domain.verification.model.VerificationCursor
import java.time.Instant
import java.time.ZoneId

interface VerificationRepositoryCustom {
    fun findPromiseRecords(
        promiseId: String,
        cursor: VerificationCursor?,
        limit: Int,
    ): List<VerificationRecord>

    fun findUserRecords(
        userId: String,
        cursor: VerificationCursor?,
        limit: Int,
    ): List<VerificationRecord>
}

data class VerificationRecord(
    val verificationId: String,

    val promiseId: String,

    val promiseTitle: String,

    val groupId: String,

    val groupName: String,

    val content: String,

    val verifiedAt: Instant,

    val ownerTimeZone: ZoneId?,
)
