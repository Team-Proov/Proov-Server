package proov.domain.verification.dto.response

import proov.domain.cheer.enums.CheerType
import proov.domain.verification.dto.projection.VerificationCheerProjection

class VerificationCheerResponse private constructor(
    val cheerType: CheerType,
    val count: Long,
) {
    companion object {
        fun from(
            projections: List<VerificationCheerProjection>,
        ): List<VerificationCheerResponse> {
            // LEFT JOIN에서 응원이 없는 인증의 null 행은 응답에 넣지 않는다.
            return projections.filter { it.cheerType != null && it.count > 0 }
                .sortedBy { it.cheerType }
                .map { VerificationCheerResponse(requireNotNull(it.cheerType), it.count) }
        }
    }
}
