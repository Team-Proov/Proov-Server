package proov.config

import org.springframework.test.context.DynamicPropertyRegistry
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64

// IntegrationSpec은 세 제공자의 Client ID를 모두 설정하므로, 운영 설정 검증이 요구하는 소셜 연결 해제 키도 함께 넣어야 한다.
// 테스트를 시작할 때 가짜 키를 만들어 저장소에 고정 비밀값이나 실제 제공자 키를 두지 않는다.
object TestOAuthCredentials {
    private val tokenEncryptionKey = randomSecret()
    private val kakaoAdminKey = randomSecret()
    private val appleKeyPair = generateAppleKeyPair()

    // 운영의 .p8 파일과 같은 PKCS#8 PEM 형식이다. 키를 파일 대신 내용으로 설정하는 경우를 테스트할 때도 쓴다.
    val applePrivateKeyPem = createApplePrivateKeyPem()

    private val applePrivateKeyPath = writeApplePrivateKey()

    // Apple에 보내는 client secret의 서명을 테스트에서 검증할 때 쓴다.
    val applePublicKey: ECPublicKey = appleKeyPair.public as ECPublicKey

    const val APPLE_TEAM_ID = "integration-team"
    const val APPLE_KEY_ID = "integration-key"

    fun register(
        registry: DynamicPropertyRegistry,
    ) {
        registry.add("proov.oauth.token-encryption-key") { tokenEncryptionKey }
        registry.add("proov.oauth.kakao.admin-key") { kakaoAdminKey }
        registry.add("proov.oauth.apple.team-id") { APPLE_TEAM_ID }
        registry.add("proov.oauth.apple.key-id") { APPLE_KEY_ID }
        registry.add("proov.oauth.apple.private-key-path") { applePrivateKeyPath.toString() }
    }

    private fun randomSecret(): String {
        val secretBytes = ByteArray(32)
        SecureRandom().nextBytes(secretBytes)

        return Base64.getEncoder().encodeToString(secretBytes)
    }

    private fun generateAppleKeyPair(): KeyPair {
        val keyPairGenerator = KeyPairGenerator.getInstance("EC")
        keyPairGenerator.initialize(ECGenParameterSpec("secp256r1"))

        return keyPairGenerator.generateKeyPair()
    }

    private fun createApplePrivateKeyPem(): String {
        val encodedKey = Base64.getMimeEncoder().encodeToString(appleKeyPair.private.encoded)

        return "-----BEGIN PRIVATE KEY-----\n$encodedKey\n-----END PRIVATE KEY-----"
    }

    // 운영과 같은 .p8(PKCS#8 PEM) 형식의 임시 파일로 써서 키 파일을 읽는 경로까지 검증한다.
    private fun writeApplePrivateKey(): Path {
        val privateKeyPath = Files.createTempFile("proov-test-apple-", ".p8")
        Files.writeString(privateKeyPath, applePrivateKeyPem)
        privateKeyPath.toFile().deleteOnExit()

        return privateKeyPath
    }
}
