package proov.domain.s3.dto.response

import java.util.UUID

data class PhotoUploadResponse(
    val photoId: UUID,
    val contentType: String,
    val sizeBytes: Long,
)
