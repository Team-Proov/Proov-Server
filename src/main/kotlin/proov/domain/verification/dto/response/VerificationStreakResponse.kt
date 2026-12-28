package proov.domain.verification.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.verification.dto.VerificationStreakResult

class VerificationStreakResponse private constructor(
    @field:Schema(description = "오늘 또는 어제까지 이어진 연속 인증 일수. 어제와 오늘 모두 인증이 없으면 0")
    val currentStreakDays: Int,

    @field:Schema(description = "지금까지 가장 길게 이어진 연속 인증 일수")
    val longestStreakDays: Int,
) {
    companion object {
        fun from(
            streak: VerificationStreakResult,
        ): VerificationStreakResponse {
            return VerificationStreakResponse(streak.currentStreakDays, streak.longestStreakDays)
        }
    }
}
