package proov.domain.promise.dto

import proov.domain.promise.dto.projection.PromiseDailyVerificationCountProjection
import proov.domain.promise.entity.Promise
import proov.domain.promise.policy.WeeklyAchievementPolicy
import java.time.LocalDate

// 공약 하나와 그 공약의 날짜별 인증 수로 달성 현황을 계산한다. 인증이 하나도 없으면 빈 목록을 넘긴다.
class PromiseAchievementResult private constructor(
    private val promise: Promise,
    // 인증이 없는 날짜는 들어 있지 않다.
    private val verificationCountsByDate: Map<LocalDate, Long>,
) {
    companion object {
        fun of(
            promise: Promise,
            dailyVerificationCounts: List<PromiseDailyVerificationCountProjection>,
        ): PromiseAchievementResult {
            // 날짜로 바로 찾아 쓸 수 있게 바꿔 둔다.
            val verificationCountsByDate = dailyVerificationCounts.associate { it.authorLocalDate to it.verificationCount }

            return PromiseAchievementResult(promise, verificationCountsByDate)
        }
    }

    // 조회 기간의 목표 대비 달성률이다. 하루 목표와 주간 목표를 넘긴 인증은 넣지 않는다.
    // 공약 기간과 겹치는 날만 계산하므로 조회 기간에 하루라도 진행하는 공약에만 쓴다.
    fun achievementRateBetween(
        startDate: LocalDate,
        endDate: LocalDate,
    ): Int {
        val firstDate = maxOf(startDate, promise.startsOn)
        val lastDate = minOf(endDate, promise.endsOn)
        val achievedVerificationCount = WeeklyAchievementPolicy.achievedVerificationCount(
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
}
