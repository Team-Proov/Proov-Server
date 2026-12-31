package proov.domain.auth.component

import org.springframework.stereotype.Component
import proov.global.config.OAuthProperties
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// Apple 재발급 토큰은 폐기 요청에 원문을 다시 보내야 하므로 해시가 아닌 AES-256-GCM으로 암호화해 보관한다.
// Proov JWT 서명키와 다른 키를 쓰고, 암호문을 소셜 계정에 묶어 다른 계정의 행에 옮겨 붙이면 복호화되지 않게 한다.
@Component
class SocialTokenCipher(
    properties: OAuthProperties,
) {
    // Apple 로그인을 켜지 않은 환경은 키가 없다. 이 경우 암호화와 복호화 요청이 들어오면 실패한다.
    private val secretKey: SecretKey? = properties.tokenEncryptionKey.takeIf { it.isNotBlank() }?.let { encodedKey ->
        val keyBytes = Base64.getDecoder().decode(encodedKey)
        SecretKeySpec(keyBytes, ALGORITHM)
    }

    private val secureRandom = SecureRandom()

    fun encrypt(
        token: String,
        accountBinding: String,
    ): String {
        // 같은 키로 암호화할 때마다 새 초기화 벡터를 쓰고 암호문 앞에 붙여 함께 보관한다.
        val initializationVector = ByteArray(IV_LENGTH)
        secureRandom.nextBytes(initializationVector)
        val cipher = createCipher(Cipher.ENCRYPT_MODE, initializationVector, accountBinding)
        val encryptedBytes = initializationVector + cipher.doFinal(token.toByteArray(Charsets.UTF_8))

        return VERSION_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(encryptedBytes)
    }

    fun decrypt(
        encryptedToken: String,
        accountBinding: String,
    ): String {
        require(encryptedToken.startsWith(VERSION_PREFIX)) { "지원하지 않는 토큰 암호화 형식입니다." }
        val encryptedBytes = Base64.getUrlDecoder().decode(encryptedToken.removePrefix(VERSION_PREFIX))
        require(encryptedBytes.size >= IV_LENGTH + TAG_LENGTH_BITS / 8) { "암호화된 토큰의 형식이 올바르지 않습니다." }

        val initializationVector = encryptedBytes.copyOfRange(0, IV_LENGTH)
        val cipherTextLength = encryptedBytes.size - IV_LENGTH
        val cipher = createCipher(Cipher.DECRYPT_MODE, initializationVector, accountBinding)
        val tokenBytes = cipher.doFinal(encryptedBytes, IV_LENGTH, cipherTextLength)

        return tokenBytes.toString(Charsets.UTF_8)
    }

    private fun createCipher(
        mode: Int,
        initializationVector: ByteArray,
        accountBinding: String,
    ): Cipher {
        val key = requireNotNull(secretKey) { "OAuth 토큰 암호화 키가 설정되지 않았습니다." }
        val parameterSpec = GCMParameterSpec(TAG_LENGTH_BITS, initializationVector)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(mode, key, parameterSpec)

        // 암호문에 포함하지 않는 인증 데이터다. 암호화할 때와 같은 소셜 계정이어야 복호화가 성공한다.
        cipher.updateAAD(accountBinding.toByteArray(Charsets.UTF_8))

        return cipher
    }

    companion object {
        // 키를 바꾸거나 방식을 바꿀 때 기존 암호문을 구분할 수 있도록 형식 버전을 앞에 붙인다.
        private const val VERSION_PREFIX = "v1."
        private const val ALGORITHM = "AES"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
        private const val TAG_LENGTH_BITS = 128
    }
}
