package proov.domain.promise.dto

import proov.domain.promise.dto.projection.PromiseDailyVerificationCountProjection
import proov.domain.promise.entity.Promise
import proov.domain.promise.policy.PromiseAchievementPolicy
import java.time.DayOfWeek
import java.time.LocalDate

// 공약 하나가 날짜별 인증으로 얼마나 진행됐는지 나타낸다. 하루 목표를 채웠는지, 주간 목표를 채웠는지, 달성률을 같은 인증 수로 계산한다.
class PromiseProgress private constructor(
    private val promise: Promise,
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

    // 하루 두 번이 목표인데 한 번만 인증했다면 아직 채우지 못한 것이다.
    fun isDailyTargetMetOn(
        date: LocalDate,
    ): Boolean {
        val verificationCount = verificationCountsByDate[date] ?: 0L

        return verificationCount >= promise.dailyTargetCount
    }

    // 그날 인증해야 하는데 아직 하루 목표를 채우지 못했는지 여부다. 주 3회 공약은 그 주에 3일을 채우면 남은 날에는 인증하지 않아도 된다.
    fun isPendingOn(
        date: LocalDate,
    ): Boolean {
        return isOngoingOn(date) && !isDailyTargetMetOn(date) && !isWeeklyTargetMetBefore(date)
    }

    // 조회 기간의 목표 대비 달성률이다. 하루 목표와 주간 목표를 넘긴 인증은 넣지 않는다.
    // 공약 기간과 겹치는 날만 계산하므로 조회 기간에 하루라도 진행하는 공약에만 쓴다.
    fun achievementRateBetween(
        startDate: LocalDate,
        endDate: LocalDate,
    ): Int {
        val firstDate = maxOf(startDate, promise.startsOn)
        val lastDate = minOf(endDate, promise.endsOn)
        val achievedVerificationCount = PromiseAchievementPolicy.achievedVerificationCount(
            startsOn = firstDate,
            endsOn = lastDate,
            weeklyTargetDays = promise.weeklyTargetDays,
            dailyTargetCount = promise.dailyTargetCount,
            verificationCountsByDate = verificationCountsByDate,
        )
        val targetVerificationCount = Promise.targetVerificationCount(
            startsOn = firstDate,
            endsOn = lastDate,
            weeklyTargetDays = promise.weeklyTargetDays,
            dailyTargetCount = promise.dailyTargetCount,
        )

        return Promise.achievementRate(achievedVerificationCount, targetVerificationCount)
    }

    // 시작일과 종료일 당일도 진행 중으로 본다.
    private fun isOngoingOn(
        date: LocalDate,
    ): Boolean {
        return date in promise.startsOn..promise.endsOn
    }

    // 그 주 월요일부터 전날까지 하루 목표를 채운 날이 주간 목표 일수에 이르렀는지 본다.
    // 그날 이후의 인증은 보지 않아, 지난 날의 인증 전 여부가 나중 인증으로 바뀌지 않는다.
    private fun isWeeklyTargetMetBefore(
        date: LocalDate,
    ): Boolean {
        val weekStartsOn = date.with(DayOfWeek.MONDAY)
        val achievedDays = weekStartsOn.datesUntil(date).filter { isDailyTargetMetOn(it) }.count()

        return achievedDays >= promise.weeklyTargetDays
    }
}
