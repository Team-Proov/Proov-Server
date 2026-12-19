package proov.domain.verification.policy

import java.time.LocalDate

// 인증한 날짜로 연속 인증 일수를 계산한다. 같은 날 여러 번 인증해도 하루로 세며, 지난 날짜는 인증 당시 저장한 값을 사용하고 오늘만 회원 시간대로 정한다.
object VerificationStreakPolicy {
    // 오늘 또는 어제까지 하루도 빠지지 않고 이어진 일수다. 어제와 오늘 모두 인증이 없으면 0이다.
    fun currentStreakDays(
        verificationDates: Collection<LocalDate>,
        today: LocalDate,
    ): Int {
        val dates = verificationDates.filter { !it.isAfter(today) }.toSet()
        var expectedDate = if (today in dates) {
            today
        } else {
            today.minusDays(1)
        }
        var streakDays = 0
        while (expectedDate in dates) {
            streakDays++
            expectedDate = expectedDate.minusDays(1)
        }

        return streakDays
    }

    // 지금까지 가장 길게 이어진 일수다. 인증한 날이 없으면 0이다.
    fun longestStreakDays(
        verificationDates: Collection<LocalDate>,
    ): Int {
        var longestDays = 0
        var streakDays = 0
        var previousDate: LocalDate? = null
        for (verifiedDate in verificationDates.toSortedSet()) {
            streakDays = if (previousDate != null && previousDate.plusDays(1) == verifiedDate) {
                streakDays + 1
            } else {
                1
            }
            longestDays = maxOf(longestDays, streakDays)
            previousDate = verifiedDate
        }

        return longestDays
    }
}
