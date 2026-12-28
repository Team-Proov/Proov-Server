package proov.domain.verification.dto

// 회원의 인증 날짜로 계산한 현재 연속 인증 일수와 최고 연속 인증 일수다.
data class VerificationStreakResult(
    val currentStreakDays: Int,
    val longestStreakDays: Int,
)
