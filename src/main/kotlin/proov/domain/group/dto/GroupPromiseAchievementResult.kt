package proov.domain.group.dto

import proov.domain.group.dto.projection.GroupPromiseProjection
import proov.domain.promise.dto.projection.PromiseDailyVerificationCountProjection
import proov.domain.promise.entity.Promise
import proov.domain.promise.policy.WeeklyAchievementPolicy
import kotlin.math.roundToInt

// 공약 한 건의 전체 기간 달성률이다. 진행 중인 모임의 평균에는 카드에서 달성률을 숨긴 종료 공약도 포함한다.
class GroupPromiseAchievementResult private constructor(
    val promise: GroupPromiseProjection,

    // 인증이 없는 공약은 0%, 종료되어 카드에 달성률을 표시하지 않는 공약은 null이다.
    val achievementRate: Int?,
) {
    companion object {
        // 공약 시작일부터 종료일까지 인정한 인증 횟수를 같은 기간의 전체 목표 횟수로 나눈다.
        fun of(
            promise: GroupPromiseProjection,
            dailyVerificationCounts: List<PromiseDailyVerificationCountProjection>,
        ): GroupPromiseAchievementResult {
            // 인증 당시 작성자의 날짜를 기준으로 하루 목표까지만 센다.
            // 매주 월요일부터 일요일까지 인증이 많은 날부터 주간 목표 일수만큼만 합산한다.
            val achievedVerificationCount = WeeklyAchievementPolicy.achievedVerificationCount(
                startsOn = promise.startsOn,
                endsOn = promise.endsOn,
                weeklyTargetDays = promise.weeklyTargetDays,
                dailyTargetCount = promise.dailyTargetCount,
                verificationCountsByDate = dailyVerificationCounts.associate { it.authorLocalDate to it.verificationCount },
            )

            // 앞으로 남은 주도 전체 목표에 포함한다. 첫 주와 마지막 주는 공약 기간에 속한 날까지만 목표 일수로 센다.
            val targetVerificationCount = Promise.targetVerificationCount(
                promise.startsOn,
                promise.endsOn,
                promise.weeklyTargetDays,
                promise.dailyTargetCount,
            )

            // 공약별 달성률을 먼저 정수 백분율로 반올림한 뒤 모임 평균을 구할 때도 이 값을 쓴다.
            val achievementRate = Promise.achievementRate(achievedVerificationCount, targetVerificationCount)

            return GroupPromiseAchievementResult(promise, achievementRate)
        }

        // 종료된 공약이나 종료된 모임의 공약도 카드는 보여 주므로 인증을 집계하지 않고 공약 정보만 남긴다.
        fun ofEnded(
            promise: GroupPromiseProjection,
        ): GroupPromiseAchievementResult {
            return GroupPromiseAchievementResult(
                promise,
                achievementRate = null,
            )
        }

        // 현재 참여자의 공약을 한 건씩 같은 비중으로 평균 낸다. 한 회원이 만든 공약이 두 개면 둘 다 포함한다.
        fun averageAchievementRate(
            promiseAchievements: List<GroupPromiseAchievementResult>,
        ): Int {
            // 진행 중인 모임에 아직 공약이 없으면 목록과 상세에 0%로 표시한다.
            if (promiseAchievements.isEmpty()) {
                return 0
            }

            // 인증이 없는 공약도 0%로 평균에 포함하고, 마지막에 모임 평균을 정수로 반올림한다.
            return promiseAchievements.mapNotNull { it.achievementRate }.average().roundToInt()
        }
    }
}
