package proov.domain.auth.dto.command

import proov.domain.user.enums.SocialProvider

class LoginCommand private constructor(
    val provider: SocialProvider,

    val idToken: String,
) {
    companion object {
        fun of(
            provider: SocialProvider,
            idToken: String,
        ): LoginCommand {
            return LoginCommand(provider, idToken)
        }
    }
}
