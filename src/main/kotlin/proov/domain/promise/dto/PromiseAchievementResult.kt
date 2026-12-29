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
    private val groupEndsOn: LocalDate?,
) {
    companion object {
        fun of(
            promise: Promise,
            dailyVerificationCounts: List<PromiseDailyVerificationCountProjection>,
            groupEndsOn: LocalDate? = null,
        ): PromiseAchievementResult {
            // 날짜로 바로 찾아 쓸 수 있게 바꿔 둔다.
            val verificationCountsByDate = dailyVerificationCounts.associate { it.authorLocalDate to it.verificationCount }

            return PromiseAchievementResult(promise, verificationCountsByDate, groupEndsOn)
        }
    }

    fun verificationCountOn(
        date: LocalDate,
    ): Long {
        return verificationCountsByDate[date] ?: 0L
    }

    // 캘린더에서 공약 하나의 하루 달성 비율을 구한다. 주 3일 하루 2회 공약도 그날 한 번 인증하면 0.5다.
    fun achievementRatioOn(
        date: LocalDate,
    ): Double? {
        // 인증이 없는 날은 Map에 없으므로 0으로 본다.
        val verificationCount = verificationCountsByDate[date] ?: 0L
        val isEveryday = promise.weeklyTargetDays == Promise.MAX_WEEKLY_TARGET_DAYS
        val isGroupEnded = groupEndsOn != null && date >= groupEndsOn

        // 공약 기간 밖과 모임 종료일부터는 집계 대상에서 뺀다.
        // 매일 하는 공약은 미인증일에도 0으로 포함하고, 주 7일 미만인 공약은 인증한 날에만 포함한다.
        if (date !in promise.startsOn..promise.endsOn || isGroupEnded || (!isEveryday && verificationCount == 0L)) {
            return null
        }

        // 초과 인증이 다른 공약의 부족한 실적을 채우지 않도록 100%까지만 인정한다.
        return (verificationCount.toDouble() / promise.dailyTargetCount).coerceAtMost(1.0)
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

    // 한 주의 인증으로 만든 결과에서 하루 목표 횟수를 모두 채운 날을 센다.
    // 주간 목표보다 많이 채워도 목표 일수까지만 세어 화면에 "주 3일 중 4일 달성"처럼 나오지 않게 한다.
    fun weeklyAchievedDays(): Int {
        val achievedDays = verificationCountsByDate.values.count { it >= promise.dailyTargetCount }

        return minOf(achievedDays, promise.weeklyTargetDays)
    }
}
