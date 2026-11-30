package proov.domain.auth.dto

import proov.domain.user.enums.SocialProvider

data class SignupIdentity(
    val provider: SocialProvider,
    val socialId: String,
    val appleCredential: AppleCredential? = null,
) {
    override fun toString(): String {
        return "SignupIdentity(provider=$provider, credentials=[REDACTED])"
    }
}
