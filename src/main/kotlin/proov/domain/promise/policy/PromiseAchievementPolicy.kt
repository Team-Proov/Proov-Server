package proov.domain.promise.policy

import java.time.DayOfWeek
import java.time.LocalDate

// 매주 월요일부터 일요일까지 날짜별로 하루 목표까지만 센 뒤, 인증 수가 가장 많은 N일만 반영한다.
// 주 3일 하루 2회 목표에 6일간 한 번씩 인증해도 3일분인 3회만 인정하므로 주간 달성률은 50%다.
object PromiseAchievementPolicy {
    // 인증 당시의 작성자 날짜를 사용한다. 첫 주와 마지막 주도 조회 기간과 공약 기간에 속한 날짜만 후보가 된다.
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

        // 한 주에 최대 7일만 비교한다. 인증한 날이 목표 일수 이하면 정렬할 필요가 없다.
        return cappedCountsByWeek.values.sumOf { dailyCounts ->
            if (dailyCounts.size <= weeklyTargetDays) {
                dailyCounts.sum()
            } else {
                dailyCounts.sortedDescending().take(weeklyTargetDays).sum()
            }
        }
    }
}
