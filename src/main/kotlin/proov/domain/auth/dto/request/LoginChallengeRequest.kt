package proov.domain.auth.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import proov.domain.user.enums.SocialProvider
import proov.global.common.validation.ValidEnum

data class LoginChallengeRequest(
    @field:NotBlank
    @field:ValidEnum(SocialProvider::class)
    @field:Schema(
        allowableValues = ["APPLE", "KAKAO", "GOOGLE"],
        requiredMode = Schema.RequiredMode.REQUIRED,
        nullable = false,
    )
    val provider: String?,
)
