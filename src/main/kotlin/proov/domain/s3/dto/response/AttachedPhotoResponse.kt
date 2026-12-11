package proov.domain.s3.dto.response

import java.util.UUID

data class AttachedPhotoResponse(
    val photoId: UUID,
    val url: String,
)
