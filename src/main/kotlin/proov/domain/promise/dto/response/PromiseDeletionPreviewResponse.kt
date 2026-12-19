package proov.domain.promise.dto.response

import proov.domain.promise.dto.projection.PromiseDeletionPreviewProjection

class PromiseDeletionPreviewResponse private constructor(
    val promiseTitle: String,
    val verificationCount: Long,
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
