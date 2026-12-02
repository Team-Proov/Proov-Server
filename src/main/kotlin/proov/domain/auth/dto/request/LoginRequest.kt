package proov.domain.auth.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import proov.domain.auth.dto.command.LoginCommand
import proov.domain.user.enums.SocialProvider
import proov.global.common.extension.ofIgnoreCase
import proov.global.common.validation.ValidEnum
import proov.global.common.validation.requireText

data class LoginRequest(
    @field:Schema(
        description = "소셜 로그인 제공자. 대소문자를 구분하지 않습니다.",
        allowableValues = ["APPLE", "KAKAO", "GOOGLE"],
        nullable = false,
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    @field:NotBlank
    @field:ValidEnum(SocialProvider::class)
    val provider: String?,

    @field:NotBlank
    @field:Schema(
        description = "제공자가 발급한 OIDC ID 토큰",
        nullable = false,
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    @field:Size(max = 16_384)
    val idToken: String?,
) {
    fun toCommand(): LoginCommand {
        return LoginCommand(
            provider = ofIgnoreCase<SocialProvider>(provider),
            idToken = idToken.requireText(),
        )
    }
}
