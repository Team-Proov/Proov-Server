package proov.domain.promise.repository

import java.time.LocalDate
import java.time.ZoneId

interface PromiseRepositoryCustom {
    fun lockDestinationMembership(
        userId: String,
        sourceMembershipId: String,
        destinationGroupId: String,
    ): String?

    fun summarizeActivity(
        promiseId: String,
        zoneId: ZoneId,
        today: LocalDate,
    ): PromiseActivity
}

data class PromiseActivity(
    val verificationCount: Long,

    val currentStreakDays: Int,
)
