package proov.domain.cheer.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.cheer.dto.projection.ReceivedCheerSummaryProjection
import proov.domain.cheer.enums.CheerType
import java.time.Instant

// 공약 상세의 받은 응원 탭에 표시할 전체 개수와 유형별 목록이다.
class ReceivedCheerListResponse private constructor(
    @field:Schema(description = "공약과 공약의 인증에 받은 전체 응원 수. 받은 응원이 없으면 0")
    val receivedCheerCount: Long,

    @field:Schema(description = "한 번 이상 받은 응원 유형. 마지막으로 받은 시각의 최신순")
    val cheers: List<ReceivedCheer>,
) {
    companion object {
        fun from(
            summaries: List<ReceivedCheerSummaryProjection>,
        ): ReceivedCheerListResponse {
            // 받은 응원이 없을 때 남는 LEFT JOIN 행은 카드에서 제외한다. 조회 권한이 없으면 서비스가 이미 404로 응답한다.
            val cheers = summaries.mapNotNull(ReceivedCheer::from)

            // 모든 유형을 한 번에 조회하므로 별도의 전체 건수 조회가 필요 없다.
            return ReceivedCheerListResponse(cheers.sumOf { it.receivedCount }, cheers)
        }
    }

    class ReceivedCheer private constructor(
        val cheerType: CheerType,
        val receivedCount: Long,
        val lastReceivedAt: Instant,
    ) {
        companion object {
            fun from(
                summary: ReceivedCheerSummaryProjection,
            ): ReceivedCheer? {
                val cheerType = summary.cheerType ?: return null
                val lastReceivedAt = summary.lastReceivedAt ?: return null

                return ReceivedCheer(cheerType, summary.receivedCount, lastReceivedAt)
            }
        }
    }
}
