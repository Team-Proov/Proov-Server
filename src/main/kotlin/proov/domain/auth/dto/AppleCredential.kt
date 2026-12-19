package proov.domain.auth.dto

// Apple 인가 코드를 교환해 받은 재발급 토큰이다. 원문은 담지 않고 암호문과 발급 대상 Client ID만 전달한다.
// 자동 toString에 암호문이 섞이지 않도록 data class로 만들지 않는다.
class AppleCredential private constructor(
    val clientId: String,
    val encryptedRefreshToken: String,
) {
    companion object {
        fun of(
            clientId: String,
            encryptedRefreshToken: String,
        ): AppleCredential {
            return AppleCredential(clientId, encryptedRefreshToken)
        }
    }
}
