package proov.domain.promise.repository

import java.time.Instant

interface PromiseRepositoryCustom {
    fun findGroupIdByOwner(
        promiseId: String,
        userId: String,
    ): String?

    fun findGroupId(
        promiseId: String,
    ): String?

    fun deleteVerificationHistory(
        promiseId: String,
        deletedAt: Instant,
    )

    fun deleteWithHistoryPolicy(
        promiseId: String,
        deletedAt: Instant,
        historyRetained: Boolean,
    )
}
