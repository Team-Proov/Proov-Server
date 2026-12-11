package proov.domain.auth.token

import org.springframework.stereotype.Component
import proov.global.config.OAuthProperties
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// 폐기 API에 다시 제출할 토큰은 해시가 아닌 인증된 암호화로 보관한다. JWT 서명키와는 분리한다.
@Component
class SocialTokenCipher(
    properties: OAuthProperties,
) {
    private val key = properties.tokenEncryptionKey.takeIf { it.isNotBlank() }
        ?.let {
            SecretKeySpec(
                Base64.getDecoder().decode(it),
                "AES",
            )
        }
    private val secureRandom = SecureRandom()

    fun encrypt(
        token: String,
        accountBinding: String,
    ): String {
        val nonce = ByteArray(12).also(secureRandom::nextBytes)
        val cipher = cipher(Cipher.ENCRYPT_MODE, nonce, accountBinding)

        return "v1." + Base64.getUrlEncoder().withoutPadding().encodeToString(nonce + cipher.doFinal(token.toByteArray(Charsets.UTF_8)))
    }

    fun decrypt(
        encryptedToken: String,
        accountBinding: String,
    ): String {
        require(encryptedToken.startsWith("v1.")) { "지원하지 않는 토큰 암호화 형식입니다." }
        val bytes = Base64.getUrlDecoder().decode(encryptedToken.removePrefix("v1."))
        require(bytes.size >= 28) { "암호화된 토큰의 형식이 올바르지 않습니다." }

        return cipher(
            Cipher.DECRYPT_MODE,
            bytes.copyOfRange(0, 12),
            accountBinding,
        )
            .doFinal(
                bytes.copyOfRange(12, bytes.size),
            ).toString(Charsets.UTF_8)
    }

    private fun cipher(
        mode: Int,
        nonce: ByteArray,
        accountBinding: String,
    ): Cipher {
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(
                mode,
                requireNotNull(key) { "OAuth 토큰 암호화 키가 설정되지 않았습니다." },
                GCMParameterSpec(128, nonce),
            )
            updateAAD(accountBinding.toByteArray(Charsets.UTF_8))
        }
    }
}
