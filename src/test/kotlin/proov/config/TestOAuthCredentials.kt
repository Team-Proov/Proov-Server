package proov.config

import org.springframework.test.context.DynamicPropertyRegistry
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.util.Base64

// 테스트 시작 시 가짜 키를 생성해 저장소에 고정 비밀값이나 실제 제공자 키를 넣지 않는다.
object TestOAuthCredentials {
    private val encryptionKey = randomSecret()
    private val kakaoAdminKey = randomSecret()
    private val appleKeyPair = KeyPairGenerator.getInstance("EC")
        .apply { initialize(ECGenParameterSpec("secp256r1")) }
        .generateKeyPair()
    val applePublicKey: java.security.interfaces.ECPublicKey = appleKeyPair.public as java.security.interfaces.ECPublicKey
    private val applePrivateKeyPath = Files.createTempFile("proov-test-apple-", ".p8").also { path ->
        val encodedKey = Base64.getMimeEncoder().encodeToString(appleKeyPair.private.encoded)
        Files.writeString(
            path,
            "-----BEGIN PRIVATE KEY-----\n$encodedKey\n-----END PRIVATE KEY-----",
        )
        path.toFile().deleteOnExit()
    }

    fun register(
        registry: DynamicPropertyRegistry,
    ) {
        registry.add("proov.oauth.token-encryption-key") { encryptionKey }
        registry.add("proov.oauth.kakao.admin-key") { kakaoAdminKey }
        registry.add("proov.oauth.apple.team-id") { "integration-team" }
        registry.add("proov.oauth.apple.key-id") { "integration-key" }
        registry.add("proov.oauth.apple.private-key-path") { applePrivateKeyPath.toString() }
    }

    private fun randomSecret(): String {
        val bytes = ByteArray(32).also(SecureRandom()::nextBytes)

        return Base64.getEncoder().encodeToString(bytes)
    }
}
