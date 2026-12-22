package proov.domain.promise.policy

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit

// 공약 달성률에 넣는 인증 수를 정한다. 인증은 하루에 몇 번이든 할 수 있지만, 달성률에는 하루 목표 횟수까지만 넣는다.
// 한 주(월요일~일요일)에는 그 주의 목표까지만 넣는다. 그 주의 목표는 주간 목표 일수와 그 주에 공약 기간이 걸친 날 수 중 작은 값에 하루 목표 횟수를 곱한 값이다.
// 그래서 첫날 전체 목표만큼 인증해도 달성률이 한 번에 100이 되지 않고, 넣는 수는 전체 목표 인증 횟수(Promise.targetVerificationCount)를 넘지 않는다.
object PromiseAchievementPolicy {
    // 날짜는 인증할 때 저장한 작성자 날짜다. 공약 기간 밖의 날짜는 넣지 않는다.
    fun achievedVerificationCount(
        startsOn: LocalDate,
        endsOn: LocalDate,
        weeklyTargetDays: Int,
        dailyTargetCount: Int,
        verificationCountsByDate: Map<LocalDate, Long>,
    ): Long {
        val dailyCap = dailyTargetCount.toLong()
        val cappedCountsByWeek = verificationCountsByDate.entries
            .filter { it.key in startsOn..endsOn }
            .groupBy(
                { it.key.with(DayOfWeek.MONDAY) },
                { minOf(it.value, dailyCap) },
            )

        return cappedCountsByWeek.entries.sumOf { (weekStartsOn, cappedCounts) ->
            val weeklyCap = weeklyTargetCount(weekStartsOn, startsOn, endsOn, weeklyTargetDays, dailyTargetCount)
            val cappedWeekCount = cappedCounts.sum()

            minOf(cappedWeekCount, weeklyCap)
        }
    }

    // Promise.targetVerificationCount와 같은 기준으로, 공약 기간이 걸친 날이 주간 목표 일수보다 적은 주는 걸친 날만큼만 목표로 본다.
    private fun weeklyTargetCount(
        weekStartsOn: LocalDate,
        startsOn: LocalDate,
        endsOn: LocalDate,
        weeklyTargetDays: Int,
        dailyTargetCount: Int,
    ): Long {
        val firstDay = maxOf(weekStartsOn, startsOn)
        val weekEndsOn = weekStartsOn.with(DayOfWeek.SUNDAY)
        val lastDay = minOf(weekEndsOn, endsOn)
        val daysInPromise = ChronoUnit.DAYS.between(firstDay, lastDay) + 1
        val weeklyTargetDayCount = weeklyTargetDays.toLong()

        return minOf(weeklyTargetDayCount, daysInPromise) * dailyTargetCount
    }
}
