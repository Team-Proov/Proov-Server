package proov.domain.verification.policy

import java.time.LocalDate

// 인증한 날짜로 연속 인증 일수를 계산한다. 같은 날 여러 번 인증해도 하루로 세며, 지난 날짜는 인증 당시 저장한 값을 사용하고 오늘만 회원 시간대로 정한다.
object VerificationStreakPolicy {
    // 오늘 또는 어제까지 하루도 빠지지 않고 이어진 일수다. 어제와 오늘 모두 인증이 없으면 0이다.
    fun currentStreakDays(
        verificationDates: Collection<LocalDate>,
        today: LocalDate,
    ): Int {
        val dates = verificationDates.toSet()
        val latestDate = dates.maxOrNull() ?: return 0

        // 마지막 인증이 어제보다 이르면 이미 끊긴 기록이다. 어제라면 오늘 인증할 시간이 남아 있어 끊긴 것으로 보지 않는다.
        if (latestDate.isBefore(today.minusDays(1))) {
            return 0
        }

        // 날짜가 더 늦은 시간대로 옮기면 이미 인증한 날짜가 오늘보다 하루 뒤일 수 있다.
        // 이동만으로 연속 일수가 줄지 않도록 오늘이 아니라 마지막으로 인증한 날짜부터 거꾸로 센다.
        // 예: 20, 21, 22, 23, 26, 27일에 인증했고 오늘이 28일이면 27일과 26일을 세고 25일에서 멈춰 2일이다.
        var expectedDate = latestDate
        var streakDays = 0
        while (expectedDate in dates) {
            streakDays++
            expectedDate = expectedDate.minusDays(1)
        }

        return streakDays
    }

    // 지금까지 가장 길게 이어진 일수다. 인증한 날이 없으면 0이다.
    // 예: 20, 21, 22, 23, 26, 27일에 인증했으면 20~23일이 가장 길어 4일이다.
    fun longestStreakDays(
        verificationDates: Collection<LocalDate>,
    ): Int {
        var longestDays = 0
        var streakDays = 0
        var previousDate: LocalDate? = null

        // 이른 날짜부터 한 번만 훑으며 이어진 일수를 센다.
        for (verifiedDate in verificationDates.toSortedSet()) {
            val isConsecutive = previousDate?.plusDays(1) == verifiedDate

            // 전날에도 인증했으면 하루를 더하고, 하루라도 비었으면 이 날짜를 첫날로 다시 센다.
            streakDays = if (isConsecutive) {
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
