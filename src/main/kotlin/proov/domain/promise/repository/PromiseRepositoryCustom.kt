package proov.domain.promise.repository

import java.time.Instant

interface PromiseRepositoryCustom {
    fun findGroupIdByPromiseIdAndAuthorId(
        promiseId: String,
        authorId: String,
    ): String?

    fun findGroupIdByPromiseId(
        promiseId: String,
    ): String?

    fun deleteVerificationsAndCheersByPromiseId(
        promiseId: String,
        deletedAt: Instant,
    )
}
