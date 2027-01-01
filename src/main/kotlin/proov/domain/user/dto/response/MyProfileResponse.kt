package proov.domain.user.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.user.entity.User

// 마이페이지에 표시하는 내 정보다.
class MyProfileResponse private constructor(
    val id: String,
    val nickname: String,

    @field:Schema(description = "모임장 또는 일반 멤버로 참여 중이며 아직 종료되지 않은 모임 수")
    val ongoingGroupCount: Long,
) {
    companion object {
        fun from(
            user: User,
            ongoingGroupCount: Long,
        ): MyProfileResponse {
            return MyProfileResponse(user.id, user.nickname, ongoingGroupCount)
        }
    }
}
