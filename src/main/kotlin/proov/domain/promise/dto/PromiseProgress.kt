package proov.domain.promise.dto

import proov.domain.promise.dto.projection.PromiseDailyVerificationCountProjection
import proov.domain.promise.entity.Promise
import proov.domain.promise.policy.PromiseAchievementPolicy
import java.time.LocalDate
import java.time.temporal.ChronoUnit

// 공약 하나가 날짜별 인증으로 얼마나 진행됐는지 나타낸다. 하루 목표를 채웠는지와 전체 달성률을 같은 인증 수로 계산한다.
class PromiseProgress private constructor(
    val promise: Promise,
    private val verificationCountsByDate: Map<LocalDate, Long>,
) {
    companion object {
        // 인증이 하나도 없는 공약도 결과에 포함한다.
        fun listFrom(
            promises: List<Promise>,
            dailyVerificationCounts: List<PromiseDailyVerificationCountProjection>,
        ): List<PromiseProgress> {
            val dailyCountsByPromiseId = dailyVerificationCounts.groupBy { it.promiseId }

            return promises.map { promise ->
                val dailyCounts = dailyCountsByPromiseId[promise.id].orEmpty()
                val verificationCountsByDate = dailyCounts.associate { it.authorLocalDate to it.verificationCount }

                PromiseProgress(promise, verificationCountsByDate)
            }
        }
    }

    // 시작일과 종료일 당일도 진행 중으로 본다.
    fun isOngoingOn(
        date: LocalDate,
    ): Boolean {
        return date in promise.startsOn..promise.endsOn
    }

    // 하루 두 번이 목표인데 한 번만 인증했다면 아직 채우지 못한 것이다.
    fun isDailyTargetMetOn(
        date: LocalDate,
    ): Boolean {
        val verificationCount = verificationCountsByDate[date] ?: 0L

        return verificationCount >= promise.dailyTargetCount
    }

    fun verificationCountBetween(
        startDate: LocalDate,
        endDate: LocalDate,
    ): Long {
        return verificationCountsByDate.filterKeys { it in startDate..endDate }.values.sum()
    }

    // 조회 기간과 공약 기간이 겹치는 날마다 하루 목표 횟수를 더한다. 겹치는 날이 하루도 없으면 0이다.
    fun targetCountBetween(
        startDate: LocalDate,
        endDate: LocalDate,
    ): Long {
        val firstDate = maxOf(startDate, promise.startsOn)
        val lastDate = minOf(endDate, promise.endsOn)
        val overlappingDays = ChronoUnit.DAYS.between(firstDate, lastDate) + 1

        return maxOf(overlappingDays, 0L) * promise.dailyTargetCount
    }

    // 공약 전체 기간의 목표 대비 달성률이다. 하루 목표와 주간 목표를 넘긴 인증은 넣지 않는다.
    fun achievementRate(): Int {
        val achievedVerificationCount = PromiseAchievementPolicy.achievedVerificationCount(
            startsOn = promise.startsOn,
            endsOn = promise.endsOn,
            weeklyTargetDays = promise.weeklyTargetDays,
            dailyTargetCount = promise.dailyTargetCount,
            verificationCountsByDate = verificationCountsByDate,
        )
        val targetVerificationCount = promise.currentTargetVerificationCount()

        return Promise.achievementRate(achievedVerificationCount, targetVerificationCount)
    }
}
