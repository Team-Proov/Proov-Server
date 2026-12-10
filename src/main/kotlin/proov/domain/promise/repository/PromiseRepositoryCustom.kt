package proov.domain.promise.repository

import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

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

    fun summarizeActivities(
        promiseIds: Collection<String>,
        zoneId: ZoneId,
        today: LocalDate,
    ): Map<String, PromiseActivity>
}

data class PromiseActivity(
    val verificationCount: Long = 0,
    val currentStreakDays: Int = 0,
    val todayVerificationCount: Long = 0,
    val verificationCountsThisWeek: Map<Int, Long> = emptyMap(),
) {
    fun achievementRate(
        targetVerificationCount: Long,
    ): Int {
        return (verificationCount * 100.0 / targetVerificationCount).coerceAtMost(100.0).roundToInt()
    }
}
