package proov.domain.verification.dto.response

import proov.domain.verification.dto.projection.VerificationRecordProjection
import proov.global.common.pagination.CursorPage

class VerificationPageResponse private constructor(
    val records: List<VerificationRecordResponse>,
    val nextCursor: String?,
) {
    companion object {
        fun from(
            page: CursorPage<VerificationRecordProjection>,
        ): VerificationPageResponse {
            return VerificationPageResponse(
                records = page.items.map(VerificationRecordResponse::from),
                nextCursor = page.nextCursor?.encode(),
            )
        }
    }
}
