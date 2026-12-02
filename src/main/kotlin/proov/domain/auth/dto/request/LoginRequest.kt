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
