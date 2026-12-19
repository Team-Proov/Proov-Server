package proov.domain.auth.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import proov.domain.auth.dto.command.LoginCommand
import proov.domain.user.enums.SocialProvider
import proov.global.common.extension.ofIgnoreCase
import proov.global.common.validation.ValidEnum
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

class LoginRequest(
    @field:NotBlank
    @field:ValidEnum(SocialProvider::class)
    val provider: String,

    @field:NotBlank
    @field:Size(max = 16_384)
    val idToken: String,

    // 로그인 시작 API가 발급한 값이다. 서버가 만든 난수는 43자이며 그보다 훨씬 긴 입력은 해시하기 전에 거절한다.
    @field:NotBlank
    @field:Size(max = 128)
    val loginToken: String,

    // Apple 로그인에서 ID 토큰과 함께 받은 인가 코드다. Apple일 때만 필수이고 다른 제공자는 보내지 않는다.
    @field:Schema(description = "provider가 APPLE일 때 필수. Apple 로그인에서 ID 토큰과 함께 받은 인가 코드")
    @field:Size(max = 2_048)
    val authorizationCode: String? = null,
) {
    fun toCommand(): LoginCommand {
        val socialProvider = ofIgnoreCase<SocialProvider>(provider)

        // Apple은 인가 코드가 있어야 탈퇴 때 연결을 해제할 수 있어 코드 없는 로그인을 받지 않는다.
        if (socialProvider == SocialProvider.APPLE && authorizationCode.isNullOrBlank()) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        return LoginCommand.of(
            provider = socialProvider,
            idToken = idToken,
            loginToken = loginToken,
            authorizationCode = authorizationCode,
        )
    }
}
