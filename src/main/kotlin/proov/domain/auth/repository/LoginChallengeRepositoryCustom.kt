package proov.domain.auth.repository

import java.time.Instant

interface LoginChallengeRepositoryCustom {
    fun deleteExpiredBatch(
        now: Instant,
        batchSize: Int,
    ): Int
}
