package proov.domain.verification.repository

import proov.domain.cheer.enums.CheerType
import proov.domain.verification.dto.response.SentVerificationCheer
import proov.domain.verification.model.VerificationCursor
import java.time.Instant
import java.time.ZoneId

interface VerificationRepositoryCustom {
    fun countForResult(
        promiseId: String,
        startOfDay: Instant,
        startOfNextDay: Instant,
    ): VerificationCounts

    fun findVisibleRecord(
        verificationId: String,
        viewerId: String,
    ): VerificationRecord?

    fun findLastCheerByViewer(
        verificationId: String,
        viewerId: String,
    ): SentVerificationCheer?

    fun findUserGroups(
        userId: String,
        cursor: VerificationCursor?,
        limit: Int,
    ): List<VerificationGroup>

    fun findGroupPreviews(
        promiseIds: Collection<String>,
        previewSize: Int,
    ): List<VerificationRecord>

    fun countRecordCheers(
        verificationIds: Collection<String>,
    ): List<VerificationCheerRow>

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

data class VerificationCounts(
    val total: Long,
    val today: Long,
)

data class VerificationGroup(
    val promiseId: String,
    val promiseTitle: String,
    val groupId: String,
    val groupName: String,
    val latestVerifiedAt: Instant,
    val recordCount: Long,
)

data class VerificationCheerRow(
    val verificationId: String,
    val type: CheerType,
    val count: Long,
)

data class VerificationRecord(
    val verificationId: String,
    val promiseId: String,
    val promiseTitle: String,
    val groupId: String,
    val groupName: String,
    val content: String?,
    val verifiedAt: Instant,
    val ownerTimeZone: ZoneId?,
    val ownerId: String,
    val ownerNickname: String,
)
