package proov.domain.verification.repository

import proov.domain.verification.dto.PromiseVerificationSummary
import proov.domain.verification.dto.VerificationCheerCount
import proov.domain.verification.dto.VerificationCursor
import proov.domain.verification.dto.VerificationDetail
import proov.domain.verification.dto.VerificationRecord

interface VerificationRecordRepository {
    fun findVisibleDetail(
        verificationId: String,
        viewerId: String,
    ): VerificationDetail?

    fun findPromiseRecords(
        promiseId: String,
        cursor: VerificationCursor?,
        limit: Int,
    ): List<VerificationRecord>

    fun findLatestRecordsByPromiseIds(
        promiseIds: Collection<String>,
        limitPerPromise: Int,
    ): List<VerificationRecord>

    fun countCheersByVerificationIds(
        verificationIds: Collection<String>,
    ): List<VerificationCheerCount>

    fun findPromiseSummariesByAuthorId(
        authorId: String,
        cursor: VerificationCursor?,
        limit: Int,
    ): List<PromiseVerificationSummary>
}
