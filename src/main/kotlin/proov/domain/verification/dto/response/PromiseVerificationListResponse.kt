package proov.domain.verification.dto.response

import proov.domain.verification.dto.projection.VerificationProjection
import proov.global.common.pagination.CursorPage

// 공약 인증 내역 조회 API의 응답이다. 공약 하나의 인증을 최근 순으로 한 페이지 담는다.
class PromiseVerificationListResponse private constructor(
    val records: List<VerificationResponse>,
    // 다음 페이지를 읽을 때 cursor로 보내는 값이다. 마지막 페이지면 null이다.
    val nextCursor: String?,
) {
    companion object {
        fun from(
            page: CursorPage<VerificationProjection>,
            cheeredVerificationIds: Set<String> = emptySet(),
        ): PromiseVerificationListResponse {
            return PromiseVerificationListResponse(
                records = page.items.map { VerificationResponse.from(it, it.verificationId in cheeredVerificationIds) },
                nextCursor = page.nextCursor,
            )
        }
    }
}
