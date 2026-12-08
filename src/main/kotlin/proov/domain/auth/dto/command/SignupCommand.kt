package proov.domain.auth.dto.command

import proov.domain.user.enums.SocialProvider

class SignupCommand private constructor(
    val provider: SocialProvider,
    val idToken: String,
    val nickname: String,
) {
    companion object {
        fun of(
            provider: SocialProvider,
            idToken: String,
            nickname: String,
        ): SignupCommand {
            return SignupCommand(provider, idToken, nickname)
        }
    }
}
