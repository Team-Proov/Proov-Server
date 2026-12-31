package proov.domain.s3.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.s3.dto.PresignedImageUpload
import java.time.Instant

class ImageUploadUrlResponse private constructor(
    @field:Schema(description = "올릴 사진의 ID. PUT을 마치고 POST /api/v1/s3/images/{imageId}/complete로 완료를 확인받은 뒤 프로필, 모임, 인증 API에 전달하는 값")
    val imageId: String,

    @field:Schema(description = "파일 바이트를 그대로 PUT으로 보내는 주소. expiresAt 전에 업로드를 시작해야 함")
    val uploadUrl: String,

    @field:Schema(description = "PUT에 그대로 보낼 Content-Type, Content-Length, If-None-Match 헤더. 이미 저장한 객체는 같은 주소로 덮어쓸 수 없음")
    val uploadHeaders: Map<String, String>,

    @field:Schema(description = "uploadUrl을 쓸 수 있는 마지막 시각")
    val expiresAt: Instant,
) {
    companion object {
        fun of(
            imageId: String,
            presignedImageUpload: PresignedImageUpload,
        ): ImageUploadUrlResponse {
            return ImageUploadUrlResponse(
                imageId = imageId,
                uploadUrl = presignedImageUpload.url,
                uploadHeaders = presignedImageUpload.headers,
                expiresAt = presignedImageUpload.expiresAt,
            )
        }
    }
}
