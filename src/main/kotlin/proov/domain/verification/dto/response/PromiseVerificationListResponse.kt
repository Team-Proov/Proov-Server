package proov.domain.verification.dto.response

import proov.domain.s3.dto.response.PhotoResponse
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
            photos: Map<String, List<PhotoResponse>>,
            cheeredVerificationIds: Set<String> = emptySet(),
        ): PromiseVerificationListResponse {
            // 인증 한 건에는 사진을 한 장만 붙인다. 사진이 없는 인증은 photos에 없어 null이 된다.
            val records = page.items.map { verification ->
                VerificationResponse.from(
                    verification,
                    photos[verification.verificationId]?.firstOrNull(),
                    verification.verificationId in cheeredVerificationIds,
                )
            }

            return PromiseVerificationListResponse(
                records = records,
                nextCursor = page.nextCursor,
            )
        }
    }
}
