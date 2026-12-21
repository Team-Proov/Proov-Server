package proov.domain.promise.dto

import proov.domain.promise.dto.projection.PromiseDetailProjection

// 공약 상세 요약과 상세 정보가 함께 쓰는 최신 공약 정보와 인증 통계다.
data class PromiseDetailWithStatistics(
    val detail: PromiseDetailProjection,
    val statistics: PromiseVerificationStatistics,
)
