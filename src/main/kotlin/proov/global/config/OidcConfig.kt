package proov.global.config

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.web.client.RestOperations
import org.springframework.web.client.RestTemplate
import proov.domain.auth.client.AppleOAuthClient
import proov.domain.auth.client.KakaoOAuthClient
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.token.SocialTokenCipher
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Duration

// 소셜 검증기와 외부 클라이언트를 구성한다. 제공자별 로그인 규칙은 auth 도메인에 둔다.
@Configuration
@EnableScheduling
@EnableConfigurationProperties(OAuthProperties::class)
class OidcConfig {
    @Bean
    fun socialTokenVerifier(
        properties: OAuthProperties,
    ): SocialTokenVerifier {
        return SocialTokenVerifier(properties, externalClient())
    }

    @Bean
    fun appleOAuthClient(
        properties: OAuthProperties,
        verifier: SocialTokenVerifier,
        tokenCipher: SocialTokenCipher,
        clock: Clock,
    ): AppleOAuthClient {
        return AppleOAuthClient(properties, externalClient(), verifier, tokenCipher, clock)
    }

    @Bean
    fun kakaoOAuthClient(
        properties: OAuthProperties,
        jsonMapper: JsonMapper,
    ): KakaoOAuthClient {
        return KakaoOAuthClient(properties, externalClient(), jsonMapper)
    }

    private fun externalClient(): RestOperations {
        // 외부 장애가 요청 스레드와 작업 임대를 오래 점유하지 않도록 제한한다.
        return RestTemplate(SimpleClientHttpRequestFactory().apply {
            setConnectTimeout(CONNECT_TIMEOUT)
            setReadTimeout(READ_TIMEOUT)
        })
    }

    companion object {
        // 외부 서버와 연결을 맺는 대기를 최대 1초로 제한한다.
        private val CONNECT_TIMEOUT = Duration.ofSeconds(1)

        // 연결 후 응답 읽기 대기를 3초로 제한한다. 전체 로그인 시간의 상한은 아니다.
        private val READ_TIMEOUT = Duration.ofSeconds(3)
    }
}
