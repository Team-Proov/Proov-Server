package proov.domain.promise.dto

import proov.domain.promise.dto.projection.PromiseDailyVerificationCountProjection
import proov.domain.promise.entity.Promise
import proov.domain.promise.policy.PromiseAchievementPolicy
import proov.domain.verification.policy.VerificationStreakPolicy
import java.time.DayOfWeek
import java.time.LocalDate

// 공약 하나의 날짜별 인증으로 공약 상세 화면의 지표를 계산한다. 날짜는 인증할 때 저장한 작성자 날짜이고, 오늘도 작성자 시간대로 정한다.
class PromiseVerificationStatistics private constructor(
    private val promise: Promise,
    private val today: LocalDate,
    private val verificationCountsByDate: Map<LocalDate, Long>,
) {
    companion object {
        fun of(
            promise: Promise,
            today: LocalDate,
            dailyVerificationCounts: List<PromiseDailyVerificationCountProjection>,
        ): PromiseVerificationStatistics {
            val verificationCountsByDate = dailyVerificationCounts.associate { it.authorLocalDate to it.verificationCount }

            return PromiseVerificationStatistics(promise, today, verificationCountsByDate)
        }
    }

    // 공약 설정을 바꾸기 전 기록까지 모두 센다.
    fun verificationCount(): Long {
        return verificationCountsByDate.values.sum()
    }

    // 하루 목표와 주간 목표를 넘긴 인증은 넣지 않는다. 수정 전 인증도 지금 설정의 목표로 센다.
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

    // 종료일 당일까지는 인증할 수 있어 다음 날부터 종료된 공약으로 본다.
    fun isPromiseEnded(): Boolean {
        return promise.endsOn.isBefore(today)
    }

    fun todayVerificationCount(): Long {
        return verificationCountsByDate[today] ?: 0L
    }

    // 같은 날 여러 번 인증해도 하루로 센다.
    fun currentStreakDays(): Int {
        return VerificationStreakPolicy.currentStreakDays(verificationCountsByDate.keys, today)
    }

    // 이번 주는 홈 달력과 같이 월요일부터 일요일까지다. 하루 목표 횟수를 모두 채운 날만 달성한 날로 센다.
    // 날짜가 더 늦은 시간대로 옮기면 이미 인증한 날짜가 오늘보다 뒤일 수 있어 오늘이 아니라 일요일까지 센다.
    fun thisWeekAchievedDays(): Int {
        val monday = today.with(DayOfWeek.MONDAY)
        val sunday = today.with(DayOfWeek.SUNDAY)

        return verificationCountsByDate.count { (date, verificationCount) ->
            date in monday..sunday && verificationCount >= promise.dailyTargetCount
        }
    }
}
