package proov.global.config

import jakarta.validation.constraints.AssertTrue
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.util.Base64

/** 앱의 audience와 서버 전용 키를 환경별로 분리한다. 비밀값은 로그에 출력하지 않는다. */
@Validated
@ConfigurationProperties(prefix = "proov.oauth")
data class OAuthProperties(
    val apple: Apple = Apple(),
    val kakao: Kakao = Kakao(),
    val google: Provider = Provider(),
    val tokenEncryptionKey: String = "",
) {
    @get:AssertTrue(message = "Client ID 목록에는 공백 값을 넣을 수 없습니다.")
    val hasOnlyNonBlankClientIds: Boolean
        get() = (apple.clientIds + kakao.clientIds + google.clientIds).all { it.isNotBlank() }

    @get:AssertTrue(message = "Apple을 사용하면 Team ID, Key ID와 .p8 파일 경로가 필요합니다.")
    val isAppleConfigured: Boolean
        get() = apple.clientIds.isEmpty() ||
            listOf(apple.teamId, apple.keyId, apple.privateKeyPath).all { it.isNotBlank() }

    @get:AssertTrue(message = "Kakao를 사용하면 탈퇴 연결 해제용 Admin Key가 필요합니다.")
    val isKakaoConfigured: Boolean
        get() = kakao.clientIds.isEmpty() || kakao.adminKey.isNotBlank()

    @get:AssertTrue(message = "Apple 토큰 암호화 키는 Base64로 인코딩한 32바이트여야 합니다.")
    val isTokenEncryptionKeyValid: Boolean
        get() = if (tokenEncryptionKey.isBlank()) apple.clientIds.isEmpty() else
            runCatching { Base64.getDecoder().decode(tokenEncryptionKey).size == 32 }.getOrDefault(false)

    data class Provider(
        val clientIds: List<String> = emptyList(),
    )

    data class Apple(
        val clientIds: List<String> = emptyList(),
        val teamId: String = "",
        val keyId: String = "",
        val privateKeyPath: String = "",
        // 웹 인가 코드에만 필요하다. 등록한 반환 주소와 일치하도록 서버에서 고정한다.
        val redirectUri: String = "",
    ) {
        override fun toString(): String {
            return "Apple(credentials=[REDACTED])"
        }
    }

    data class Kakao(
        val clientIds: List<String> = emptyList(),
        val adminKey: String = "",
    ) {
        override fun toString(): String {
            return "Kakao(credentials=[REDACTED])"
        }
    }

    override fun toString(): String {
        return "OAuthProperties(credentials=[REDACTED])"
    }
}
