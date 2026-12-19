package proov.domain.s3.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.s3.dto.PresignedPhotoUpload
import java.time.Instant

class PhotoUploadUrlResponse private constructor(
    @field:Schema(description = "올릴 사진의 ID. 업로드를 마친 뒤 프로필, 모임, 인증 API에 전달하는 값")
    val photoId: String,

    @field:Schema(description = "파일 바이트를 그대로 PUT으로 보내는 주소. expiresAt 전에 업로드를 시작해야 함")
    val uploadUrl: String,

    @field:Schema(description = "PUT 요청에 같은 값으로 보내야 하는 헤더. 값이 다르면 S3가 업로드를 거절함")
    val uploadHeaders: Map<String, String>,

    @field:Schema(description = "uploadUrl을 쓸 수 있는 마지막 시각")
    val expiresAt: Instant,
) {
    companion object {
        fun of(
            photoId: String,
            presignedPhotoUpload: PresignedPhotoUpload,
        ): PhotoUploadUrlResponse {
            return PhotoUploadUrlResponse(
                photoId = photoId,
                uploadUrl = presignedPhotoUpload.url,
                uploadHeaders = presignedPhotoUpload.headers,
                expiresAt = presignedPhotoUpload.expiresAt,
            )
        }
    }
}
