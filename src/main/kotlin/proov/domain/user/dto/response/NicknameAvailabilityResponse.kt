package proov.domain.user.dto.response

import io.swagger.v3.oas.annotations.media.Schema

@ConsistentCopyVisibility
data class NicknameAvailabilityResponse private constructor(
    @field:Schema(
        description = "현재 닉네임 사용 가능 여부. 예약을 보장하지 않음",
        nullable = false,
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val available: Boolean,
) {
    companion object {
        fun of(
            available: Boolean,
        ): NicknameAvailabilityResponse {
            return NicknameAvailabilityResponse(available)
        }
    }
}
