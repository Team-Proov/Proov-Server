package proov.domain.promise.repository

import proov.domain.promise.dto.VisiblePromise
import java.time.LocalDate

interface PromiseDetailRepository {
    fun findVisibleDetail(
        promiseId: String,
        viewerId: String,
    ): VisiblePromise?

    fun countVerificationsByVerifiedOn(
        promiseId: String,
    ): Map<LocalDate, Long>
}
