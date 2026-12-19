package proov.domain.cheer.dto.response

import proov.domain.cheer.dto.projection.ReceivedCheerSummaryProjection
import proov.domain.cheer.enums.CheerType
import java.time.Instant

class ReceivedCheerResponse private constructor(
    val cheerType: CheerType,
    val receivedCount: Long,
    val lastReceivedAt: Instant,
) {
    companion object {
        fun listFrom(
            projections: List<ReceivedCheerSummaryProjection>,
        ): List<ReceivedCheerResponse> {
            // 순서는 조회 쿼리가 정한다.
            return projections.mapNotNull(::from)
        }

        private fun from(
            summary: ReceivedCheerSummaryProjection,
        ): ReceivedCheerResponse? {
            // 응원이 없는 공약의 LEFT JOIN 행은 수신 집계 목록에서 제외한다.
            val cheerType = summary.cheerType ?: return null
            val lastReceivedAt = summary.lastReceivedAt ?: return null

            return ReceivedCheerResponse(cheerType, summary.receivedCount, lastReceivedAt)
        }
    }
}
