package proov.global.config

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.web.client.RestTemplate
import java.time.Duration
import proov.domain.auth.oidc.SocialTokenVerifier

@Configuration
@EnableConfigurationProperties(OAuthProperties::class)
class OidcConfig {

    @Bean
    fun socialTokenVerifier(
        properties: OAuthProperties,
    ): SocialTokenVerifier {
        // 제공자 지연이 로그인 요청 스레드를 오래 점유하지 않게 제한한다.
        return SocialTokenVerifier(
            properties,
            RestTemplate(
                SimpleClientHttpRequestFactory().apply {
                    setConnectTimeout(CONNECT_TIMEOUT)
                    setReadTimeout(READ_TIMEOUT)
                },
            ),
        )
    }

    companion object {
        private val CONNECT_TIMEOUT = Duration.ofSeconds(1)
        private val READ_TIMEOUT = Duration.ofSeconds(3)
    }
}
