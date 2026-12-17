package proov.domain.verification.repository

import proov.domain.verification.dto.projection.PromiseVerificationsProjection
import proov.domain.verification.dto.projection.VerificationRecordProjection
import proov.global.common.pagination.CursorPage
import proov.global.common.pagination.TimeCursor

interface VerificationRecordRepository {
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
