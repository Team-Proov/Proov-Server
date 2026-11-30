package proov.domain.auth.dto

/** Redis 가입 대기와 DB에는 원문 토큰 대신 암호문만 전달한다. */
data class AppleCredential(
    val clientId: String,
    val encryptedRefreshToken: String,
) {
    override fun toString(): String {
        return "AppleCredential(credentials=[REDACTED])"
    }
}
