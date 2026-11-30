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
            setConnectTimeout(Duration.ofSeconds(1))
            setReadTimeout(Duration.ofSeconds(3))
        })
    }
}
