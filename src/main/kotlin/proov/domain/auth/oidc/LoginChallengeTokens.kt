package proov.domain.auth.oidc

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

// 로그인 토큰과 nonce는 서로 독립된 난수로 만든다. DB 유출로 원문을 재사용하지 못하게 해시만 보관한다.
internal object LoginChallengeTokens {
    private val secureRandom = SecureRandom()

    fun generate(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun hash(
        value: String,
    ): String {
        return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))
    }

    fun matchesNonce(
        nonce: String?,
        expectedHash: String,
    ): Boolean {
        if (nonce.isNullOrBlank()) return false
        return MessageDigest.isEqual(hash(nonce).toByteArray(Charsets.US_ASCII), expectedHash.toByteArray(Charsets.US_ASCII))
    }
}
