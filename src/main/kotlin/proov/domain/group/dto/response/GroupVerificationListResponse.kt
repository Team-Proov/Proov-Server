package proov.domain.group.dto.response

import proov.domain.group.dto.projection.GroupVerificationRecordProjection
import proov.global.common.pagination.CursorPage

class GroupVerificationListResponse private constructor(
    val records: List<GroupVerificationResponse>,
    val nextCursor: String?,
) {
    companion object {
        fun from(
            page: CursorPage<GroupVerificationRecordProjection>,
            cheeredVerificationIds: Set<String> = emptySet(),
        ): GroupVerificationListResponse {
            return GroupVerificationListResponse(page.items.map { GroupVerificationResponse.from(it, it.verificationId in cheeredVerificationIds) }, page.nextCursor)
        }
    }
}
