package proov.global.config

import jakarta.validation.Valid
import jakarta.validation.constraints.AssertTrue
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.util.Base64

// 환경별 Client ID를 ID 토큰의 aud와 비교해 다른 앱에 발급된 토큰의 사용을 막는다.
// 회원탈퇴 때 소셜 연결을 해제하는 서버 전용 키도 함께 받는다. Client ID를 설정해 로그인을 켠 제공자는
// 연결 해제 키가 없으면 시작 단계에서 실패하게 해, 운영에서 키 누락을 탈퇴 실패로 뒤늦게 발견하지 않게 한다.
// Client ID를 비워 둔 제공자는 키 없이도 실행되므로 로컬에서는 필요한 제공자만 설정하면 된다.
@Validated
@ConfigurationProperties(prefix = "proov.oauth")
data class OAuthProperties(
    @field:Valid
    val apple: Apple = Apple(),

    @field:Valid
    val kakao: Kakao = Kakao(),

    @field:Valid
    val google: Provider = Provider(),

    // Apple 재발급 토큰을 DB에 암호화해 보관할 때 쓰는 AES-256 키다. Base64로 인코딩한 32바이트를 받는다.
    val tokenEncryptionKey: String = "",
) {
    @get:AssertTrue(message = "Apple Client ID를 설정하면 Base64로 인코딩한 32바이트 토큰 암호화 키가 필요합니다.")
    val isTokenEncryptionKeyValid: Boolean
        get() {
            // Apple 로그인을 켜지 않았으면 저장할 재발급 토큰이 없어 키 없이도 실행한다.
            if (tokenEncryptionKey.isBlank()) {
                return apple.clientIds.isEmpty()
            }

            return runCatching { Base64.getDecoder().decode(tokenEncryptionKey).size == 32 }.getOrDefault(false)
        }

    // 자동 toString에 키가 섞여 로그에 남지 않게 한다.
    override fun toString(): String {
        return "OAuthProperties(credentials=[REDACTED])"
    }

    // 여러 앱의 audience를 허용한다. 빈 목록은 해당 제공자를 사용하지 않는 설정이며 모든 토큰을 거절한다.
    data class Provider(
        val clientIds: List<String> = emptyList(),
    ) {
        @get:AssertTrue(message = "Client ID 목록에는 공백 값을 넣을 수 없습니다.")
        val hasOnlyNonBlankClientIds: Boolean
            get() = clientIds.all { it.isNotBlank() }
    }

    // 인가 코드 교환과 토큰 폐기 요청에 보내는 client secret을 Team ID, Key ID와 .p8 키로 서명한다.
    // .p8 키는 파일 경로나 PEM 내용 중 하나로 받는다. 배포물에 키 파일을 넣을 수 없는 Lambda는 내용을 설정값으로 넣는다.
    data class Apple(
        val clientIds: List<String> = emptyList(),
        val teamId: String = "",
        val keyId: String = "",
        val privateKeyPath: String = "",
        val privateKey: String = "",
    ) {
        @get:AssertTrue(message = "Client ID 목록에는 공백 값을 넣을 수 없습니다.")
        val hasOnlyNonBlankClientIds: Boolean
            get() = clientIds.all { it.isNotBlank() }

        @get:AssertTrue(message = "Apple Client ID를 설정하면 Team ID, Key ID와 .p8 키의 내용 또는 파일 경로가 필요합니다.")
        val hasSigningKey: Boolean
            get() {
                if (clientIds.isEmpty()) {
                    return true
                }

                val hasPrivateKeySource = privateKey.isNotBlank() || privateKeyPath.isNotBlank()

                return teamId.isNotBlank() && keyId.isNotBlank() && hasPrivateKeySource
            }

        // 두 값을 모두 넣으면 어느 키로 서명하는지 설정만 보고 알 수 없으므로 하나만 받는다.
        @get:AssertTrue(message = "Apple .p8 키는 내용과 파일 경로 중 하나만 설정할 수 있습니다.")
        val hasSinglePrivateKeySource: Boolean
            get() = privateKey.isBlank() || privateKeyPath.isBlank()

        override fun toString(): String {
            return "Apple(credentials=[REDACTED])"
        }
    }

    // 회원탈퇴 때 앱 연결을 끊는 API는 앱의 Admin Key로 호출한다.
    data class Kakao(
        val clientIds: List<String> = emptyList(),
        val adminKey: String = "",
    ) {
        @get:AssertTrue(message = "Client ID 목록에는 공백 값을 넣을 수 없습니다.")
        val hasOnlyNonBlankClientIds: Boolean
            get() = clientIds.all { it.isNotBlank() }

        @get:AssertTrue(message = "Kakao Client ID를 설정하면 연결 해제에 쓰는 Admin Key가 필요합니다.")
        val hasAdminKey: Boolean
            get() = clientIds.isEmpty() || adminKey.isNotBlank()

        override fun toString(): String {
            return "Kakao(credentials=[REDACTED])"
        }
    }
}
