package proov.domain.auth.dto.command

import proov.domain.user.enums.SocialProvider

class SignUpCommand private constructor(
    val provider: SocialProvider,
    val idToken: String,
    val nickname: String,
    val loginToken: String,
) {
    companion object {
        fun of(
            provider: SocialProvider,
            idToken: String,
            nickname: String,
            loginToken: String,
        ): SignUpCommand {
            return SignUpCommand(provider, idToken, nickname, loginToken)
        }
    }
}
