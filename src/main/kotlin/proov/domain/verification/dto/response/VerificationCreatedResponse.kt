package proov.domain.verification.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.promise.entity.Promise
import proov.domain.verification.dto.projection.VerificationCountsProjection
import proov.domain.verification.entity.Verification
import java.time.Instant
import java.time.LocalDate

// 인증 완료 화면이 등록 시각과 오늘 인증 수, 달성률 변화를 다시 조회하지 않고 그대로 사용한다.
class VerificationCreatedResponse private constructor(
    val verificationId: String,
    val promiseId: String,

    @field:Schema(description = "공약이 속한 모임 ID. 완료 화면에서 모임으로 이동할 때 사용")
    val groupId: String,

    val recordedAt: Instant,

    @field:Schema(description = "인증 시각을 작성자 시간대로 바꾼 날짜")
    val verificationDate: LocalDate,

    @field:Schema(description = "이번 등록을 포함해 작성자 시간대의 오늘 이 공약에 남긴 인증 수")
    val todayVerificationCount: Long,

    val dailyTargetCount: Int,

    @field:Schema(description = "이번 등록 직전의 공약 달성률")
    val previousAchievementRate: Int,

    @field:Schema(description = "이번 등록을 반영한 공약 달성률. 공약 상세와 같은 계산이며 최대 100")
    val achievementRate: Int,
) {
    companion object {
        fun from(
            verification: Verification,
            groupId: String,
            promise: Promise,
            previousCounts: VerificationCountsProjection,
        ): VerificationCreatedResponse {
            val targetVerificationCount = promise.targetVerificationCount()

            // 집계는 저장 직전에 읽은 값이다. 방금 저장한 인증 한 건을 더해 등록 후의 수로 만든다.
            val verificationCount = previousCounts.totalCount + 1

            return VerificationCreatedResponse(
                verificationId = verification.id,
                promiseId = verification.promiseId,
                groupId = groupId,
                recordedAt = verification.recordedAt,
                verificationDate = verification.verificationDate,
                todayVerificationCount = previousCounts.todayCount + 1,
                dailyTargetCount = promise.dailyTargetCount,
                previousAchievementRate = Promise.achievementRate(previousCounts.totalCount, targetVerificationCount),
                achievementRate = Promise.achievementRate(verificationCount, targetVerificationCount),
            )
        }
    }
}
