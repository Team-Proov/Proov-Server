package proov.domain.verification.repository

import proov.domain.verification.dto.projection.PromiseVerificationsProjection
import proov.domain.verification.dto.projection.VerificationCountsProjection
import proov.domain.verification.dto.projection.VerificationDetailProjection
import proov.domain.verification.dto.projection.VerificationRecordProjection
import proov.global.common.pagination.CursorPage
import proov.global.common.pagination.TimeCursor
import java.time.LocalDate

interface VerificationRecordRepository {
    fun findVisibleDetail(
        verificationId: String,
        viewerId: String,
    ): VerificationDetailProjection?

    fun countForPromise(
        promiseId: String,
        verificationDate: LocalDate,
    ): VerificationCountsProjection

    fun findPromiseRecords(
        promiseId: String,
        cursor: TimeCursor?,
        size: Int,
    ): CursorPage<VerificationRecordProjection>

    fun findMyPromiseRecords(
        authorId: String,
        cursor: TimeCursor?,
        size: Int,
        recordSize: Int,
    ): CursorPage<PromiseVerificationsProjection>
}
