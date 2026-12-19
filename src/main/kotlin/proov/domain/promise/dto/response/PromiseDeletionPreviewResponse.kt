package proov.domain.promise.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.promise.dto.projection.PromiseDeletionPreviewProjection

@Schema(description = "공약 삭제 확인 팝업에 표시할 정보")
class PromiseDeletionPreviewResponse private constructor(
    val promiseTitle: String,

    @field:Schema(description = "삭제하면 함께 사라지는 인증 수")
    val verificationCount: Long,

    @field:Schema(description = "삭제하면 함께 사라지는, 공약과 그 인증에 받은 응원 수")
    val receivedCheerCount: Long,
) {
    companion object {
        fun from(
            deletionPreview: PromiseDeletionPreviewProjection,
        ): PromiseDeletionPreviewResponse {
            return PromiseDeletionPreviewResponse(
                promiseTitle = deletionPreview.promiseTitle,
                verificationCount = deletionPreview.verificationCount,
                receivedCheerCount = deletionPreview.receivedCheerCount,
            )
        }
    }
}
