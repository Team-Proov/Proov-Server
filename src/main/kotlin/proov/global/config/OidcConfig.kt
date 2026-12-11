package proov.global.config

import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.restclient.RestTemplateBuilder
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.web.client.RestOperations
import proov.domain.auth.client.AppleOAuthClient
import proov.domain.auth.client.KakaoOAuthClient
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.token.SocialTokenCipher
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Duration

// 소셜 검증기의 생성과 외부 공개키 조회 설정만 담당한다. 제공자별 로그인 규칙은 auth 도메인에 둔다.
@Configuration
@EnableScheduling
@EnableConfigurationProperties(OAuthProperties::class)
class OidcConfig {

    @Bean
    fun oidcRestOperations(
        builder: RestTemplateBuilder,
    ): RestOperations {
        // 공개키 서버의 지연이 요청 스레드를 오래 점유하지 않도록 연결과 읽기 대기를 제한한다.
        val requestFactory = SimpleClientHttpRequestFactory().apply {
            setConnectTimeout(CONNECT_TIMEOUT)
            setReadTimeout(READ_TIMEOUT)
        }

        // Boot가 주입한 관측 설정을 유지해야 공개키와 코드 교환 호출도 같은 trace로 추적할 수 있다.
        return builder.requestFactory { requestFactory }.build()
    }

    @Bean
    fun socialTokenVerifier(
        properties: OAuthProperties,
        @Qualifier("oidcRestOperations") restOperations: RestOperations,
    ): SocialTokenVerifier {
        // 제공자 지연이 로그인 요청 스레드를 오래 점유하지 않게 제한한다.
        return SocialTokenVerifier(properties, restOperations)
    }

    @Bean
    fun appleOAuthClient(
        properties: OAuthProperties,
        @Qualifier("oidcRestOperations") restOperations: RestOperations,
        verifier: SocialTokenVerifier,
        tokenCipher: SocialTokenCipher,
        clock: Clock,
        jsonMapper: JsonMapper,
    ): AppleOAuthClient {
        return AppleOAuthClient(properties, restOperations, verifier, tokenCipher, clock, jsonMapper)
    }

    @Bean
    fun kakaoOAuthClient(
        properties: OAuthProperties,
        @Qualifier("oidcRestOperations") restOperations: RestOperations,
        jsonMapper: JsonMapper,
    ): KakaoOAuthClient {
        return KakaoOAuthClient(properties, restOperations, jsonMapper)
    }

    companion object {
        // 공개키 서버와 연결을 맺을 때 최대 1초 기다린다.
        private val CONNECT_TIMEOUT = Duration.ofSeconds(1)

        // 연결 후 응답 데이터를 읽는 대기를 3초로 제한한다. 로그인 요청 전체의 제한 시간은 아니다.
        private val READ_TIMEOUT = Duration.ofSeconds(3)
    }
}
