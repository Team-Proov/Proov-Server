package proov.domain.auth.dto.request

import jakarta.validation.constraints.NotBlank
import proov.domain.auth.dto.command.LoginStartCommand
import proov.domain.user.enums.SocialProvider
import proov.global.common.extension.ofIgnoreCase
import proov.global.common.validation.ValidEnum

data class LoginStartRequest(
    @field:NotBlank
    @field:ValidEnum(SocialProvider::class)
    val provider: String,
) {
    fun toCommand(): LoginStartCommand {
        return LoginStartCommand.of(ofIgnoreCase<SocialProvider>(provider))
    }
}
