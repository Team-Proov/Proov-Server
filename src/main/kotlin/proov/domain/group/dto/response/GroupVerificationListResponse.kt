package proov.domain.group.dto.response

import proov.domain.group.dto.projection.GroupVerificationRecordProjection
import proov.domain.s3.dto.response.ImageResponse
import proov.global.common.pagination.CursorPage

class GroupVerificationListResponse private constructor(
    val records: List<GroupVerificationResponse>,
    val nextCursor: String?,
) {
    companion object {
        fun from(
            page: CursorPage<GroupVerificationRecordProjection>,
            images: Map<String, ImageResponse>,
        ): GroupVerificationListResponse {
            // 사진이 없는 인증은 images에 없어 null이 된다.
            val records = page.items.map { verificationRecord ->
                GroupVerificationResponse.from(
                    verificationRecord,
                    images[verificationRecord.verificationId],
                )
            }

            return GroupVerificationListResponse(records, page.nextCursor)
        }
    }
}
