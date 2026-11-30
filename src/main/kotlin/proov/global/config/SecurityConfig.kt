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
            csrf { disable() }
            httpBasic { disable() }
            formLogin { disable() }
            logout { disable() }
            sessionManagement { sessionCreationPolicy = SessionCreationPolicy.STATELESS }
            authorizeHttpRequests {
                PERMIT_ALL.forEach { authorize(it, permitAll) }
                PUBLIC_POST_PATHS.forEach { authorize(HttpMethod.POST, it, permitAll) }
                authorize(HttpMethod.GET, NICKNAME_AVAILABILITY_PATH, permitAll)
                authorize(anyRequest, authenticated)
            }
            oauth2ResourceServer {
                jwt { }
                bearerTokenResolver = BearerTokenResolver { request ->
                    if (isPublicAuthRequest(request)) {
                        null
                    } else {
                        defaultBearerTokenResolver.resolve(request)
                    }
                }
                authenticationEntryPoint = jwtAuthenticationEntryPoint
            }
            exceptionHandling {
                authenticationEntryPoint = jwtAuthenticationEntryPoint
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
        private val PUBLIC_POST_PATHS = arrayOf("/api/v1/auth/challenges", "/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/users")
        private val PERMIT_ALL = arrayOf(
            // Swagger UI
            "/swagger-ui.html",
            "/swagger-ui/**",
            "/v3/api-docs/**",

            // Actuator
            "/actuator/health",

            // Error
            "/error",
        )
    }
}
