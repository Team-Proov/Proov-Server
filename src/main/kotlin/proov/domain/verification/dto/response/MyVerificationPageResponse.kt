package proov.domain.verification.dto.response

import proov.domain.s3.dto.response.PhotoResponse
import proov.domain.verification.dto.projection.PromiseVerificationsProjection
import proov.global.common.pagination.CursorPage

class MyVerificationPageResponse private constructor(
    val promises: List<PromiseVerificationsResponse>,
    val nextCursor: String?,
) {
    companion object {
        fun from(
            page: CursorPage<PromiseVerificationsProjection>,
            photos: Map<String, List<PhotoResponse>>,
        ): MyVerificationPageResponse {
            return MyVerificationPageResponse(
                promises = page.items.map { PromiseVerificationsResponse.from(it, photos) },
                nextCursor = page.nextCursor?.encode(),
            )
        }
    }
}
