package proov.domain.auth.dto.command

import proov.domain.user.enums.SocialProvider

class LoginStartCommand private constructor(
    val provider: SocialProvider,
) {
    companion object {
        fun of(
            provider: SocialProvider,
        ): LoginStartCommand {
            return LoginStartCommand(provider)
        }
    }
}
