package proov.domain.promise.repository

import java.time.LocalDate

interface PromiseRepositoryCustom {
    fun lockDestinationMembership(
        userId: String,
        sourceMembershipId: String,
        destinationGroupId: String,
    ): String?

    fun summarizeActivity(
        promiseId: String,
        zoneId: String,
        today: LocalDate,
    ): PromiseActivity
}

data class PromiseActivity(
    val verificationCount: Long,
    val currentStreakDays: Int,
)
