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
        // 조회 기간과 공약 기간이 겹치는 첫날과 마지막 날이다.
        val firstDate = maxOf(startDate, promise.startsOn)
        val lastDate = minOf(endDate, promise.endsOn)

        // 겹치는 기간에 인정하는 인증 수다. 하루 목표까지만 세고, 한 주에서는 많이 인증한 날부터 주간 목표 일수만큼만 더한다.
        val achievedVerificationCount = WeeklyAchievementPolicy.achievedVerificationCount(
            startsOn = firstDate,
            endsOn = lastDate,
            weeklyTargetDays = promise.weeklyTargetDays,
            dailyTargetCount = promise.dailyTargetCount,
            verificationCountsByDate = verificationCountsByDate,
        )

        // 겹치는 기간에 채워야 하는 인증 수다. 공약이 이틀만 걸친 주는 최대 이틀만 목표에 넣는다.
        val targetVerificationCount = Promise.targetVerificationCount(
            startsOn = firstDate,
            endsOn = lastDate,
            weeklyTargetDays = promise.weeklyTargetDays,
            dailyTargetCount = promise.dailyTargetCount,
        )

        // 목표 대비 인정한 인증 수를 0~100의 정수로 반올림한다.
        return Promise.achievementRate(achievedVerificationCount, targetVerificationCount)
    }
}
