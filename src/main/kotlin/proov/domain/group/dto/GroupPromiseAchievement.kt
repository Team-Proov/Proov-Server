package proov.domain.group.dto

import proov.domain.group.dto.projection.GroupPromiseProjection
import proov.domain.promise.dto.projection.PromiseDailyVerificationCountProjection
import proov.domain.promise.entity.Promise
import proov.domain.promise.policy.PromiseAchievementPolicy
import java.time.LocalDate
import kotlin.math.roundToInt

// 모임의 공약 하나와 그 달성률이다. 공약 카드와 모임 평균 달성률이 같은 값을 쓴다.
class GroupPromiseAchievement private constructor(
    val promise: GroupPromiseProjection,
    val achievementRate: Int,
) {
    companion object {
        // 인증이 하나도 없는 공약도 달성률 0으로 결과에 포함한다.
        fun listFrom(
            promises: List<GroupPromiseProjection>,
            dailyVerificationCounts: List<PromiseDailyVerificationCountProjection>,
        ): List<GroupPromiseAchievement> {
            val dailyCountsByPromiseId = dailyVerificationCounts.groupBy { it.promiseId }

            return promises.map { promise ->
                val dailyCounts = dailyCountsByPromiseId[promise.promiseId].orEmpty()
                val verificationCountsByDate = dailyCounts.associate { it.authorLocalDate to it.verificationCount }
                val achievementRate = calculateAchievementRate(promise, verificationCountsByDate)

                GroupPromiseAchievement(promise, achievementRate)
            }
        }

        fun averageAchievementRate(
            promiseAchievements: List<GroupPromiseAchievement>,
        ): Int {
            if (promiseAchievements.isEmpty()) {
                return 0
            }

            return promiseAchievements.map { it.achievementRate }.average().roundToInt()
        }

        // 같은 날 여러 번 인증해도 하루 목표와 주간 목표까지만 넣는다.
        private fun calculateAchievementRate(
            promise: GroupPromiseProjection,
            verificationCountsByDate: Map<LocalDate, Long>,
        ): Int {
            val achievedVerificationCount = PromiseAchievementPolicy.achievedVerificationCount(
                startsOn = promise.startsOn,
                endsOn = promise.endsOn,
                weeklyTargetDays = promise.weeklyTargetDays,
                dailyTargetCount = promise.dailyTargetCount,
                verificationCountsByDate = verificationCountsByDate,
            )
            val targetVerificationCount = Promise.targetVerificationCount(
                promise.startsOn,
                promise.endsOn,
                promise.weeklyTargetDays,
                promise.dailyTargetCount,
            )

            return Promise.achievementRate(achievedVerificationCount, targetVerificationCount)
        }
    }
}
