package proov.domain.auth.dto.command

import proov.domain.user.enums.SocialProvider

class LoginChallengeCommand private constructor(
    val provider: SocialProvider,
) {
    companion object {
        fun of(
            provider: SocialProvider,
        ): LoginChallengeCommand {
            return LoginChallengeCommand(provider)
        }
    }
}
