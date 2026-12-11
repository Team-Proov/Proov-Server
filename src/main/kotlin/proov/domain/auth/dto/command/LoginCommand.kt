package proov.domain.auth.dto.command

import proov.domain.user.enums.SocialProvider

class LoginCommand private constructor(
    val provider: SocialProvider,
    val idToken: String,
    val loginToken: String,
    val authorizationCode: String?,
) {
    companion object {
        fun of(
            provider: SocialProvider,
            idToken: String,
            loginToken: String,
            authorizationCode: String? = null,
        ): LoginCommand {
            return LoginCommand(provider, idToken, loginToken, authorizationCode)
        }
    }
}
