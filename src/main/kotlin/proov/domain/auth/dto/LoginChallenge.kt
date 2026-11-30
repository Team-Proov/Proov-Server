package proov.domain.auth.dto

import proov.domain.user.enums.SocialProvider

data class LoginChallenge(
    val provider: SocialProvider,
    val nonce: String,
) {
    override fun toString(): String {
        return "LoginChallenge(provider=$provider, nonce=[REDACTED])"
    }
}
