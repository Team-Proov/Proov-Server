package proov.domain.promise.dto

// 공약에 남긴 누적 인증 수, 달성률에 넣는 인증 수, 작성자 시간대의 오늘 인증 수, 작성자 시간대 날짜로 센 현재 연속 인증 일수와 이번 주 달성 일수다.
// 달성률에 넣는 인증 수는 하루는 하루 목표 횟수까지, 한 주(월~일)는 그 주 목표까지만 센 수라 누적 인증 수보다 작을 수 있다.
data class PromiseVerificationStatistics(
    val verificationCount: Long,
    val achievedVerificationCount: Long,
    val todayVerificationCount: Long,
    val currentStreakDays: Int,
    val thisWeekAchievedDays: Int,
)
