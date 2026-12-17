package proov.domain.verification.dto.response

import proov.domain.cheer.enums.CheerType
import proov.domain.verification.dto.projection.VerificationCheerProjection

class VerificationCheerResponse private constructor(
    val cheerType: CheerType,
    val count: Long,
) {
    companion object {
        // 인증 한 건에 달린 응원의 유형별 건수를 응원 유형 순서로 반환한다.
        fun listFrom(
            projections: List<VerificationCheerProjection>,
        ): List<VerificationCheerResponse> {
            // 응원이 없는 인증은 LEFT JOIN 때문에 유형이 null인 행 하나로 조회된다. 그 행은 응답에 넣지 않는다.
            return projections.mapNotNull { projection ->
                val cheerType = projection.cheerType ?: return@mapNotNull null

                VerificationCheerResponse(cheerType, projection.count)
            }.sortedBy { it.cheerType }
        }
    }
}
