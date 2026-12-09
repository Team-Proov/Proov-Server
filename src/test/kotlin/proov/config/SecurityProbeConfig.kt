package proov.config

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.core.annotation.Order
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.web.SecurityFilterChain
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import proov.global.auth.jwt.handler.JwtAccessDeniedHandler
import proov.global.auth.jwt.handler.JwtAuthenticationEntryPoint

// 운영 API에 임의 권한을 추가하지 않고 401과 403을 요청 수준에서 검증한다.
@TestConfiguration(proxyBeanMethods = false)
@Import(SecurityProbeController::class)
class SecurityProbeConfig {
    @Bean
    @Order(0)
    fun authorizationProbeFilterChain(
        http: HttpSecurity,
        entryPoint: JwtAuthenticationEntryPoint,
        deniedHandler: JwtAccessDeniedHandler,
    ): SecurityFilterChain {
        http.securityMatcher("/test/admin")
        http {
            csrf { disable() }
            sessionManagement { sessionCreationPolicy = SessionCreationPolicy.STATELESS }
            authorizeHttpRequests {
                authorize(
                    anyRequest,
                    hasAuthority("SCOPE_admin"),
                )
            }
            oauth2ResourceServer {
                jwt { }
                authenticationEntryPoint = entryPoint
            }
            exceptionHandling {
                authenticationEntryPoint = entryPoint
                accessDeniedHandler = deniedHandler
            }
        }

        return http.build()
    }
}

@RestController
class SecurityProbeController {
    @GetMapping("/test/me")
    fun me(
        @AuthenticationPrincipal jwt: Jwt,
    ): Map<String, String?> {
        return mapOf("userId" to jwt.subject)
    }

    @GetMapping("/test/admin")
    fun admin(): Map<String, String> {
        return mapOf("result" to "ok")
    }
}
