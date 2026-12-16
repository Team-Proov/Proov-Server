package proov.domain.verification.dto.response

import proov.domain.s3.dto.response.PhotoResponse
import proov.domain.verification.dto.projection.VerificationRecordProjection
import proov.global.common.pagination.CursorPage

class VerificationPageResponse private constructor(
    val records: List<VerificationRecordResponse>,
    val nextCursor: String?,
) {
    companion object {
        fun from(
            page: CursorPage<VerificationRecordProjection>,
            photos: Map<String, List<PhotoResponse>>,
        ): VerificationPageResponse {
            return VerificationPageResponse(
                records = page.items.map { VerificationRecordResponse.from(it, photos[it.verificationId]?.firstOrNull()) },
                nextCursor = page.nextCursor?.encode(),
            )
        }
    }
}
