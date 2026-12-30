package proov.domain.verification.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.promise.dto.PromiseAchievementResult
import proov.domain.promise.dto.projection.PromiseDailyVerificationCountProjection
import proov.domain.promise.entity.Promise
import proov.domain.verification.entity.Verification
import java.time.Instant
import java.time.LocalDate

// 인증 완료 화면에 실제 인증 횟수와 이번 인증으로 달라진 공약 전체 기간의 달성률을 함께 내려준다.
class VerificationCreatedResponse private constructor(
    val verificationId: String,
    val promiseId: String,

    // 인증 등록 요청을 받은 UTC 시각이다.
    val recordedAtUtc: Instant,

    // 같은 시각을 작성자의 시간대로 계산해 확정한 달력 날짜다.
    val authorLocalDate: LocalDate,

    @field:Schema(description = "작성자 날짜 기준으로 이번 인증까지 포함한 오늘의 실제 인증 횟수. 하루 목표를 초과할 수 있다")
    val todayVerificationCount: Long,

    @field:Schema(description = "공약에서 정한 하루 목표 인증 횟수")
    val dailyTargetCount: Int,

    @field:Schema(description = "이번 인증을 등록하기 직전의 공약 달성률(%)")
    val previousAchievementRate: Int,

    @field:Schema(description = "이번 인증을 반영한 공약 달성률(%). 공약 요약의 achievementRate와 같은 계산")
    val achievementRate: Int,
) {
    companion object {
        // 저장 후 한 번 조회한 날짜별 인증 수로 등록 직전과 직후의 달성률을 모두 구한다.
        fun of(
            verification: Verification,
            promise: Promise,
            dailyVerificationCounts: List<PromiseDailyVerificationCountProjection>,
        ): VerificationCreatedResponse {
            // 저장한 인증이 포함된 날짜는 반드시 한 행이다. 목표를 넘긴 인증도 오늘 횟수에는 모두 포함한다.
            val todayCount = dailyVerificationCounts.single { it.authorLocalDate == verification.authorLocalDate }

            // 오늘 인증 한 건이 이번 주에 인정하는 날짜를 바꿀 수 있어, 직전 달성률도 같은 정책으로 다시 계산한다.
            val previousDailyVerificationCounts = dailyVerificationCounts.map { dailyCount ->
                if (dailyCount.authorLocalDate == todayCount.authorLocalDate) {
                    dailyCount.copy(verificationCount = dailyCount.verificationCount - 1)
                } else {
                    dailyCount
                }
            }

            // 공약 요약과 같은 기간을 써야 등록 직후 요약을 다시 조회해도 같은 달성률이 나온다.
            val previousAchievement = PromiseAchievementResult.of(promise, previousDailyVerificationCounts)
            val currentAchievement = PromiseAchievementResult.of(promise, dailyVerificationCounts)

            return VerificationCreatedResponse(
                verificationId = verification.id,
                promiseId = verification.promiseId,
                recordedAtUtc = verification.recordedAtUtc,
                authorLocalDate = verification.authorLocalDate,
                todayVerificationCount = todayCount.verificationCount,
                dailyTargetCount = promise.dailyTargetCount,
                previousAchievementRate = previousAchievement.achievementRateBetween(promise.startsOn, promise.endsOn),
                achievementRate = currentAchievement.achievementRateBetween(promise.startsOn, promise.endsOn),
            )
        }
    }
}
