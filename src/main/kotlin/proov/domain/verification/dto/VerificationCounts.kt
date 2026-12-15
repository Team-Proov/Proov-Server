package proov.domain.verification.dto

// 공약에 남긴 누적 인증 수와 그 가운데 작성자 시간대의 하루 동안 남긴 인증 수다.
data class VerificationCounts(
    val totalCount: Long,
    val todayCount: Long,
)
