package proov.global.config

import jakarta.servlet.http.HttpServletRequest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver
import org.springframework.security.web.SecurityFilterChain
import proov.global.auth.jwt.handler.JwtAccessDeniedHandler
import proov.global.auth.jwt.handler.JwtAuthenticationEntryPoint

// 요청 → Bearer 인증 → 경로 권한 검사 → DispatcherServlet 순서로 보호한다.
// 인증 실패는 401 진입점, 인증 후 권한 부족은 403 핸들러가 공통 예외 응답으로 연결한다.
@Configuration
class SecurityConfig(
    private val jwtAuthenticationEntryPoint: JwtAuthenticationEntryPoint,
    private val jwtAccessDeniedHandler: JwtAccessDeniedHandler,
) {

    @Bean
    fun securityFilterChain(
        http: HttpSecurity,
    ): SecurityFilterChain {
        val defaultBearerTokenResolver = DefaultBearerTokenResolver()

        http {
            // 쿠키나 폼 로그인 대신 Authorization 헤더를 사용하는 API이므로 기본 로그인과 세션 보호 기능을 끈다.
            csrf { disable() }
            httpBasic { disable() }
            formLogin { disable() }
            logout { disable() }
            sessionManagement { sessionCreationPolicy = SessionCreationPolicy.STATELESS }

            // 로그인과 공개 운영 경로만 익명으로 허용한다. 현재 나머지 경로는 인증 여부만 확인한다.
            authorizeHttpRequests {
                PERMIT_ALL.forEach { authorize(it, permitAll) }
                PUBLIC_POST_PATHS.forEach { authorize(HttpMethod.POST, it, permitAll) }
                authorize(HttpMethod.GET, NICKNAME_AVAILABILITY_PATH, permitAll)
                authorize(anyRequest, authenticated)
            }

            oauth2ResourceServer {
                // 직접 JWT 필터를 만들지 않고 Spring의 Bearer 필터와 JwtDecoder로 우리 Access Token을 검증한다.
                jwt { }

                // 로그인은 본문의 ID 토큰으로 인증한다. 앱에 남은 오래된 Bearer 헤더가 새 로그인을 막지 않게 한다.
                bearerTokenResolver = BearerTokenResolver { request ->
                    if (isPublicAuthRequest(request)) {
                        null
                    } else {
                        defaultBearerTokenResolver.resolve(request)
                    }
                }

                // Bearer 토큰 추출이나 JWT 검증 자체가 실패한 경우의 401 처리다.
                authenticationEntryPoint = jwtAuthenticationEntryPoint
            }

            exceptionHandling {
                // 토큰 없이 보호 경로를 호출한 경우도 같은 401 응답을 사용한다.
                authenticationEntryPoint = jwtAuthenticationEntryPoint

                // 인증된 사용자의 권한이 부족한 경우에는 재로그인이 아닌 403으로 구분한다.
                accessDeniedHandler = jwtAccessDeniedHandler
            }
        }

        return http.build()
    }

    private fun isPublicAuthRequest(
        request: HttpServletRequest,
    ): Boolean {
        val requestPath = request.requestURI.removePrefix(request.contextPath)
        return when (request.method) {
            HttpMethod.POST.name() -> requestPath in PUBLIC_POST_PATHS
            HttpMethod.GET.name() -> requestPath == NICKNAME_AVAILABILITY_PATH
            else -> false
        }
    }

    companion object {
        private const val NICKNAME_AVAILABILITY_PATH = "/api/v1/nicknames/availability"
        // 공개 인증 흐름이 이전 Access Token의 만료 때문에 막히지 않게 경로를 함께 관리한다.
        private val PUBLIC_POST_PATHS = arrayOf("/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/users")
        private val PERMIT_ALL = arrayOf(
            // 인증 없이 API 문서를 확인할 수 있도록 공개한다. 문서 Bean은 prod에서 비활성화한다.
            "/swagger-ui.html",
            "/swagger-ui/**",
            "/v3/api-docs/**",

            // 로드밸런서와 배포 환경의 상태 점검에 필요한 경로만 공개한다.
            "/actuator/health",

            // 오류 디스패치가 다시 인증에 막혀 원래 오류를 덮어쓰지 않게 한다.
            "/error",
        )
    }
}
