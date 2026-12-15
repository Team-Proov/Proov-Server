package proov.domain.s3.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.s3.enums.PhotoContentType

class PhotoUploadResponse private constructor(
    @field:Schema(description = "저장한 사진의 ID. 프로필, 모임, 인증 API에 전달하는 값")
    val photoId: String,

    @field:Schema(description = "서버가 확인한 사진 형식. image/jpeg 또는 image/png")
    val contentType: String,

    @field:Schema(description = "저장한 파일의 바이트 수")
    val sizeBytes: Long,
) {
    companion object {
        fun of(
            photoId: String,
            contentType: PhotoContentType,
            sizeBytes: Long,
        ): PhotoUploadResponse {
            return PhotoUploadResponse(photoId, contentType.mimeType, sizeBytes)
        }
    }
}
