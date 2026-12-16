package proov.domain.promise.repository

import proov.domain.promise.dto.projection.VisiblePromiseProjection
import java.time.LocalDate

interface PromiseDetailRepository {
    fun findVisibleDetail(
        promiseId: String,
        viewerId: String,
    ): VisiblePromiseProjection?

    fun countVerificationsByDate(
        promiseId: String,
    ): Map<LocalDate, Long>
}
