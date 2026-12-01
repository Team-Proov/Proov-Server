package proov.domain.auth.token

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.HexFormat

object OpaqueTokens {
    private val secureRandom = SecureRandom()

    fun generate(): String {
        return Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(32).also(secureRandom::nextBytes))
    }

    fun hash(
        token: String,
    ): String {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8)))
    }
}
