package proov.domain.user.dto.response

import proov.domain.s3.dto.response.AttachedPhotoResponse

data class UserProfileResponse(
    val id: String,
    val nickname: String,
    val photo: AttachedPhotoResponse?,
)
