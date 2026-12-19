package proov.domain.group.dto.response

import proov.domain.s3.dto.response.PhotoResponse
import proov.domain.group.dto.projection.GroupVerificationRecordProjection
import proov.global.common.pagination.CursorPage

class GroupVerificationListResponse private constructor(
    val records: List<GroupVerificationResponse>,
    val nextCursor: String?,
) {
    companion object {
        fun from(
            page: CursorPage<GroupVerificationRecordProjection>,
            photos: Map<String, PhotoResponse>,
        ): GroupVerificationListResponse {
            val records = page.items.map { GroupVerificationResponse.from(it, photos[it.verificationId]) }

            return GroupVerificationListResponse(records, page.nextCursor)
        }
    }
}
