package proov.domain.auth.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import proov.domain.auth.dto.command.LoginCommand
import proov.domain.user.enums.SocialProvider
import proov.global.common.extension.ofIgnoreCase
import proov.global.common.validation.ValidEnum
import proov.global.common.validation.requireText
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

data class LoginRequest(
    @field:Schema(
        description = "소셜 로그인 제공자. 대소문자 구분 없음",
        allowableValues = ["APPLE", "KAKAO", "GOOGLE"],
        nullable = false,
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    @field:NotBlank
    @field:ValidEnum(SocialProvider::class)
    val provider: String?,

    @field:NotBlank
    @field:Size(max = 16_384)
    @field:Schema(description = "소셜 로그인 제공자가 발급한 ID 토큰", nullable = false, requiredMode = Schema.RequiredMode.REQUIRED)
    val idToken: String?,
    @field:Size(max = 2_048)
    @field:Schema(description = "Apple 로그인에서 필수인 일회용 인가 코드", nullable = true)
    val authorizationCode: String? = null,
) {
    fun toCommand(): LoginCommand {
        val socialProvider = ofIgnoreCase<SocialProvider>(provider)
        if (socialProvider == SocialProvider.APPLE && authorizationCode.isNullOrBlank()) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }
        return LoginCommand(socialProvider, idToken.requireText(), authorizationCode)
    }

    override fun toString(): String {
        return "LoginRequest(provider=$provider, credentials=[REDACTED])"
    }
}
