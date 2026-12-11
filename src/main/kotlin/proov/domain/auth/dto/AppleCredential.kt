package proov.domain.auth.dto

// 가입 토큰과 DB에는 외부 재발급 토큰의 원문 대신 암호문만 전달한다.
data class AppleCredential(
    val clientId: String,
    val encryptedRefreshToken: String,
) {
    override fun toString(): String {
        return "AppleCredential(credentials=[REDACTED])"
    }
}
