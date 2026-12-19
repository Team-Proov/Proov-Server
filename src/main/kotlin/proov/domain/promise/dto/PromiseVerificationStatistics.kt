package proov.domain.promise.dto

// 공약에 남긴 누적 인증 수와 작성자 시간대 날짜로 센 현재 연속 인증 일수다.
data class PromiseVerificationStatistics(
    val verificationCount: Long,
    val currentStreakDays: Int,
)
