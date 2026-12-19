package proov.domain.user.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.s3.dto.response.PhotoResponse
import proov.domain.user.entity.User

class UserProfileResponse private constructor(
    val id: String,
    val nickname: String,

    @field:Schema(description = "프로필 사진. 설정하지 않았으면 null이며 앱이 기본 이미지를 표시")
    val profilePhoto: PhotoResponse?,
) {
    companion object {
        fun from(
            user: User,
            profilePhoto: PhotoResponse?,
        ): UserProfileResponse {
            return UserProfileResponse(user.id, user.nickname, profilePhoto)
        }
    }
}
