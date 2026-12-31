package proov.global.config

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.Authentication
import org.springframework.security.web.SecurityFilterChain
import java.security.MessageDigest

// Prometheus가 긁어 가는 지표 경로만 맡는 보안 체인이다. 지표에는 API 경로별 호출량과 오류 현황이 담겨 공개하지 않는다.
// 수집기는 앱 사용자의 JWT를 가질 수 없으므로 이 경로만 수집 전용 계정의 HTTP Basic 인증으로 확인하고,
// 그 밖의 모든 경로는 SecurityConfig의 JWT 체인이 그대로 맡는다.
@Configuration
@EnableConfigurationProperties(MonitoringProperties::class)
class MonitoringSecurityConfig(
    private val properties: MonitoringProperties,
) {
    // 모든 요청을 받는 JWT 체인보다 먼저 검사해야 이 경로가 Bearer 인증으로 넘어가지 않는다.
    @Bean
    @Order(1)
    fun metricsSecurityFilterChain(
        http: HttpSecurity,
    ): SecurityFilterChain {
        http {
            securityMatcher(METRICS_PATH)

            // 수집기는 요청마다 계정을 보내므로 세션과 CSRF 토큰을 만들지 않는다.
            csrf { disable() }
            sessionManagement { sessionCreationPolicy = SessionCreationPolicy.STATELESS }

            authorizeHttpRequests { authorize(anyRequest, authenticated) }

            // 계정이 하나뿐이라 회원 저장소를 거치지 않고 설정값과 직접 비교한다. 전역 인증 구성에는 영향을 주지 않는다.
            authenticationManager = AuthenticationManager { authentication -> authenticateCollector(authentication) }
            httpBasic { }
        }

        return http.build()
    }

    private fun authenticateCollector(
        authentication: Authentication,
    ): Authentication {
        val submittedPassword = authentication.credentials?.toString().orEmpty()
        val isUsernameMatched = matches(authentication.name, properties.metricsUsername)
        val isPasswordMatched = matches(submittedPassword, properties.metricsPassword)

        // 비밀번호를 설정하지 않은 서버는 빈 비밀번호를 보낸 요청도 통과시키지 않는다.
        if (properties.metricsPassword.isBlank() || !isUsernameMatched || !isPasswordMatched) {
            throw BadCredentialsException("지표 수집 계정이 올바르지 않습니다.")
        }

        return UsernamePasswordAuthenticationToken.authenticated(
            authentication.name,
            null,
            emptyList(),
        )
    }

    // 일치한 글자 수에 따라 비교 시간이 달라지지 않게 해 응답 시간으로 계정을 추측하지 못하게 한다.
    private fun matches(
        submitted: String,
        expected: String,
    ): Boolean {
        return MessageDigest.isEqual(
            submitted.toByteArray(),
            expected.toByteArray(),
        )
    }

    companion object {
        private const val METRICS_PATH = "/actuator/prometheus"
    }
}
