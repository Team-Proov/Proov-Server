package proov.domain.verification.dto.response

import proov.domain.cheer.enums.CheerType
import proov.domain.verification.dto.projection.VerificationCheerCountProjection

// 인증 한 건이 받은 응원 한 유형과 그 건수다.
class VerificationCheerCountResponse private constructor(
    val cheerType: CheerType,
    val count: Long,
) {
    companion object {
        // 인증 한 건의 응원 집계를 응원 유형 순서로 응답 목록으로 옮긴다.
        fun listFrom(
            projections: List<VerificationCheerCountProjection>,
        ): List<VerificationCheerCountResponse> {
            // 응원이 없는 인증은 LEFT JOIN 때문에 유형이 null인 행 하나로 조회된다. 그 행은 응답에 넣지 않는다.
            return projections.mapNotNull { projection ->
                val cheerType = projection.cheerType ?: return@mapNotNull null

                VerificationCheerCountResponse(cheerType, projection.count)
            }.sortedBy { it.cheerType }
        }
    }
}
