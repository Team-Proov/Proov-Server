package proov.domain.s3.dto.response

import io.swagger.v3.oas.annotations.media.Schema

class ImageUploadCompletedResponse private constructor(
    @field:Schema(description = "업로드를 확인한 사진 ID. 프로필, 모임, 인증 API에 전달하는 값")
    val imageId: String,
) {
    companion object {
        fun of(
            imageId: String,
        ): ImageUploadCompletedResponse {
            return ImageUploadCompletedResponse(imageId)
        }
    }
}
