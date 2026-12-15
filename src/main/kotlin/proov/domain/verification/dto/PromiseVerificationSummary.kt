package proov.domain.verification.dto

import java.time.Instant

// 내가 인증을 남긴 공약 하나의 전체 인증 수와 가장 최근 인증 시각이다. 인증이 없는 공약은 조회 결과에 없다.
data class PromiseVerificationSummary(
    val promiseId: String,
    val promiseTitle: String,
    val groupId: String,
    val groupName: String,
    val verificationCount: Long,
    val latestVerifiedAt: Instant,
)
