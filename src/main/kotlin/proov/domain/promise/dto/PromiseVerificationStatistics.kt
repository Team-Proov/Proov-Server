package proov.domain.promise.dto

// 공약에 남긴 누적 인증 수, 작성자 시간대의 오늘 인증 수, 작성자 시간대 날짜로 센 현재 연속 인증 일수와 이번 주 달성 일수다.
data class PromiseVerificationStatistics(
    val verificationCount: Long,
    val todayVerificationCount: Long,
    val currentStreakDays: Int,
    val thisWeekAchievedDays: Int,
)
