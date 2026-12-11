package proov.domain.auth.dto

import proov.domain.user.enums.SocialProvider

data class UnlinkClaim(
    val taskId: String,
    val leaseToken: String,
    val provider: SocialProvider,
    val socialId: String,
    val appleCredential: AppleCredential?,
) {
    override fun toString(): String {
        return "UnlinkClaim(taskId=$taskId, provider=$provider, credentials=[REDACTED])"
    }
}
