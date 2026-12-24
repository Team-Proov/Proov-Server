package proov.domain.promise.dto

import proov.domain.promise.dto.projection.PromiseDailyVerificationCountProjection
import proov.domain.promise.entity.Promise
import proov.domain.promise.policy.PromiseAchievementPolicy
import java.time.LocalDate

// 공약 하나와 그 공약의 날짜별 인증 수다. 하루의 완료 여부와 달성률을 같은 기록으로 계산한다.
class PromiseVerificationHistory private constructor(
    private val promise: Promise,
    private val verificationCountsByDate: Map<LocalDate, Long>,
) {
    companion object {
        // 인증이 없는 공약도 빠뜨리지 않고 빈 기록으로 만든다.
        fun listFrom(
            promises: List<Promise>,
            dailyVerificationCounts: List<PromiseDailyVerificationCountProjection>,
        ): List<PromiseVerificationHistory> {
            val dailyCountsByPromiseId = dailyVerificationCounts.groupBy { it.promiseId }

            return promises.map { promise ->
                val verificationCountsByDate = dailyCountsByPromiseId[promise.id].orEmpty()
                    .associate { it.authorLocalDate to it.verificationCount }

                PromiseVerificationHistory(promise, verificationCountsByDate)
            }
        }
    }

    // 시작일과 종료일 당일도 공약 기간이다.
    fun isOngoingOn(
        date: LocalDate,
    ): Boolean {
        return date in promise.startsOn..promise.endsOn
    }

    // 하루 목표 횟수를 모두 채워야 완료다. 하루 두 번이 목표인데 한 번만 인증했다면 인증 전이다.
    fun isCompletedOn(
        date: LocalDate,
    ): Boolean {
        val verificationCount = verificationCountsByDate[date] ?: 0L

        return verificationCount >= promise.dailyTargetCount
    }

    // 공약 전체 목표 대비 이 기록에 담긴 인증의 비율이다. 하루 목표와 주간 목표를 넘긴 인증은 넣지 않는다.
    fun achievementRate(): Int {
        val achievedVerificationCount = PromiseAchievementPolicy.achievedVerificationCount(
            promise.startsOn,
            promise.endsOn,
            promise.weeklyTargetDays,
            promise.dailyTargetCount,
            verificationCountsByDate,
        )

        return Promise.achievementRate(achievedVerificationCount, promise.currentTargetVerificationCount())
    }
}
