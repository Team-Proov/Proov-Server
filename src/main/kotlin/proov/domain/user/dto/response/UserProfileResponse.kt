package proov.domain.user.dto.response

import proov.domain.user.entity.User

class UserProfileResponse private constructor(
    val id: String,
    val nickname: String,
) {
    companion object {
        fun from(
            user: User,
        ): UserProfileResponse {
            return UserProfileResponse(user.id, user.nickname)
        }
    }
}
