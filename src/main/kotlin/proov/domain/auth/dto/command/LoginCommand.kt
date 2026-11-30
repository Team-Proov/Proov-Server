package proov.domain.auth.dto.command

import proov.domain.user.enums.SocialProvider

data class LoginCommand(
    val provider: SocialProvider,
    val idToken: String,
    val loginToken: String,
    val authorizationCode: String? = null,
) {
    override fun toString(): String {
        return "LoginCommand(provider=$provider, credentials=[REDACTED])"
    }
}
