package proov.domain.user.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.user.entity.User

@ConsistentCopyVisibility
data class MeResponse private constructor(
    @field:Schema(
        description = "회원 TSID",
        minLength = 13,
        maxLength = 13,
        nullable = false,
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val id: String,
    @field:Schema(
        description = "익명 닉네임",
        nullable = false,
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val nickname: String,
) {
    companion object {
        fun from(
            user: User,
        ): MeResponse {
            return MeResponse(user.id, user.nickname)
        }
    }
}
