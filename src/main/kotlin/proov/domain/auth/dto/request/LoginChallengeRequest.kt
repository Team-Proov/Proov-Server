package proov.domain.auth.dto.request

import jakarta.validation.constraints.NotBlank
import proov.domain.auth.dto.command.LoginChallengeCommand
import proov.domain.user.enums.SocialProvider
import proov.global.common.extension.ofIgnoreCase
import proov.global.common.validation.ValidEnum

data class LoginChallengeRequest(
    @field:NotBlank
    @field:ValidEnum(SocialProvider::class)
    val provider: String,
) {
    fun toCommand(): LoginChallengeCommand {
        return LoginChallengeCommand.of(ofIgnoreCase<SocialProvider>(provider))
    }
}
