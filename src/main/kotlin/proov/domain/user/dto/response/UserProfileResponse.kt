package proov.domain.user.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.user.entity.User

class UserProfileResponse private constructor(
    val id: String,
    val nickname: String,

    @field:Schema(description = "저장된 기기 시간대의 IANA 지역 이름. 아직 저장하지 않았으면 null이며 서버는 한국 시간으로 날짜를 계산")
    val timeZone: String?,
) {
    companion object {
        fun from(
            user: User,
        ): UserProfileResponse {
            return UserProfileResponse(
                user.id,
                user.nickname,
                user.timeZone?.id,
            )
        }
    }
}
