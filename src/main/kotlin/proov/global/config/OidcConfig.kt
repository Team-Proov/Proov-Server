package proov.global.config

import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.web.client.RestOperations
import org.springframework.web.client.RestTemplate
import proov.domain.auth.oidc.SocialTokenVerifier
import java.time.Duration

// 소셜 검증기의 생성과 외부 공개키 조회 설정만 담당한다. 제공자별 로그인 규칙은 auth 도메인에 둔다.
@Configuration
@EnableConfigurationProperties(OAuthProperties::class)
class OidcConfig {

    @Bean
    fun oidcRestOperations(): RestOperations {
        // 공개키 서버의 지연이 요청 스레드를 오래 점유하지 않도록 연결과 읽기 대기를 제한한다.
        val requestFactory = SimpleClientHttpRequestFactory().apply {
            setConnectTimeout(CONNECT_TIMEOUT)
            setReadTimeout(READ_TIMEOUT)
        }

        return RestTemplate(requestFactory)
    }

    @Bean
    fun socialTokenVerifier(
        properties: OAuthProperties,
        @Qualifier("oidcRestOperations") restOperations: RestOperations,
    ): SocialTokenVerifier {
        // 제공자 지연이 로그인 요청 스레드를 오래 점유하지 않게 제한한다.
        return SocialTokenVerifier(properties, restOperations)
    }

    companion object {
        // 공개키 서버와 연결을 맺을 때 최대 1초 기다린다.
        private val CONNECT_TIMEOUT = Duration.ofSeconds(1)

        // 연결 후 응답 데이터를 읽는 대기를 3초로 제한한다. 로그인 요청 전체의 제한 시간은 아니다.
        private val READ_TIMEOUT = Duration.ofSeconds(3)
    }
}
