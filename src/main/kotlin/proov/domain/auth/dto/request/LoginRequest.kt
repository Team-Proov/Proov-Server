package proov.domain.auth.dto.request

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import proov.domain.auth.dto.command.LoginCommand
import proov.domain.user.enums.SocialProvider
import proov.global.common.extension.ofIgnoreCase
import proov.global.common.validation.ValidEnum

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
) {
    fun toCommand(): LoginCommand {
        return LoginCommand.of(
            provider = ofIgnoreCase<SocialProvider>(provider),
            idToken = idToken,
            loginToken = loginToken,
        )
    }
}
