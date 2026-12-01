package proov.domain.auth.dto

import proov.domain.user.enums.SocialProvider

data class VerifiedSocialIdentity(
    val provider: SocialProvider,
    val socialId: String,
    val clientId: String,
)
