package proov.domain.auth

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.hamcrest.Matchers.containsInAnyOrder
import org.mockito.BDDMockito.given
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.core.annotation.Order
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.security.web.SecurityFilterChain
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import proov.TestcontainersConfiguration
import proov.domain.auth.oidc.SocialTokenVerifier
import proov.domain.auth.dto.VerifiedSocialIdentity
import proov.domain.auth.client.KakaoOAuthClient
import proov.domain.user.enums.SocialProvider
import proov.global.auth.jwt.handler.JwtAccessDeniedHandler
import proov.global.auth.jwt.handler.JwtAuthenticationEntryPoint
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration::class, AuthIntegrationTests.AuthorizationProbeConfiguration::class)
class AuthIntegrationTests(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val jwtEncoder: JwtEncoder,
    @Autowired private val jsonMapper: JsonMapper,
) {

    @MockitoBean
    private lateinit var socialTokenVerifier: SocialTokenVerifier
    @MockitoBean
    private lateinit var kakaoClient: KakaoOAuthClient

    @BeforeEach
    fun setUp() {
        jdbcTemplate.update("delete from refresh_tokens")
        jdbcTemplate.update("delete from social_credentials")
        jdbcTemplate.update("delete from social_unlink_tasks")
        jdbcTemplate.update("delete from user_withdrawals")
        jdbcTemplate.update("delete from users")
        jdbcTemplate.update(
            "insert into users (id, social_provider, social_id, nickname, nickname_key, created_at, updated_at) values (?, ?, ?, '테스트 회원', '테스트 회원', now(), now())",
            USER_ID,
            SocialProvider.KAKAO.name,
            SOCIAL_ID,
        )
    }

    @Test
    fun loginIssuesAccessTokenForRegisteredUser() {
        mockMvc.perform(login("KAKAO", REGISTERED_ID_TOKEN))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.tokens.accessToken").isNotEmpty)
            .andExpect(jsonPath("$.data.tokens.accessTokenExpiresAt").isNotEmpty)
    }

    @Test
    fun loginSucceedsEvenWithStaleBearerHeader() {
        mockMvc.perform(login("KAKAO", REGISTERED_ID_TOKEN).header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
            .andExpect(status().isOk)
    }

    @Test
    fun loginAcceptsLowercaseProvider() {
        mockMvc.perform(login("kakao", REGISTERED_ID_TOKEN))
            .andExpect(status().isOk)
    }

    @Test
    fun swaggerDeclaresProviderValuesAndRequiredRequestFields() {
        mockMvc.perform(get("/v3/api-docs"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.components.schemas.LoginRequest.properties.provider.enum", containsInAnyOrder("APPLE", "KAKAO", "GOOGLE")))
            .andExpect(jsonPath("$.components.schemas.LoginRequest.required", containsInAnyOrder("provider", "idToken")))
            .andExpect(jsonPath("$.components.schemas.LoginRequest.properties.loginToken").doesNotExist())
            .andExpect(jsonPath("$.paths['/api/v1/auth/challenges']").doesNotExist())
    }

    @Test
    fun loginRequiresSignupForUnknownSocialAccount() {
        mockMvc.perform(login("KAKAO", UNREGISTERED_ID_TOKEN))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.status").value("SIGNUP_REQUIRED"))
            .andExpect(jsonPath("$.data.signupToken").isNotEmpty)
    }

    @Test
    fun loginRejectsInvalidIdToken() {
        mockMvc.perform(login("KAKAO", FORGED_ID_TOKEN))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("INVALID_ID_TOKEN"))
    }

    @Test
    fun providerFailureIsUnavailableRatherThanUnauthorized() {
        mockMvc.perform(login("KAKAO", UNAVAILABLE_ID_TOKEN))
            .andExpect(status().isServiceUnavailable)
            .andExpect(jsonPath("$.code").value("SOCIAL_LOGIN_UNAVAILABLE"))
    }

    @Test
    fun loginRejectsBlankIdTokenBeforeVerification() {
        mockMvc.perform(login("KAKAO", " "))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
            .andExpect(jsonPath("$.errors.idToken").exists())
    }

    @Test
    fun loginRejectsUnsupportedProvider() {
        mockMvc.perform(login("NAVER", REGISTERED_ID_TOKEN))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
            .andExpect(jsonPath("$.errors.provider").exists())
    }

    @Test
    fun accessTokenAuthenticatesRequest() {
        mockMvc.perform(get(PROTECTED_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer ${loginAndGetAccessToken()}"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.userId").value(USER_ID))
    }

    @Test
    fun missingTokenIsUnauthorized() {
        mockMvc.perform(get(PROTECTED_PATH))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
    }

    @Test
    fun authenticatedRequestWithoutRequiredAuthorityIsForbidden() {
        mockMvc.perform(get("/test/admin").with(jwt().authorities(SimpleGrantedAuthority("SCOPE_member"))))
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.code").value("FORBIDDEN"))
            .andExpect(jsonPath("$.status").value(403))
    }

    @Test
    fun anonymousRequestToTheSameAuthorityProtectedPathIsUnauthorized() {
        mockMvc.perform(get("/test/admin"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
    }

    @Test
    fun malformedTokenIsInvalid() {
        mockMvc.perform(get(PROTECTED_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("INVALID_TOKEN"))
    }

    @Test
    fun expiredTokenIsDistinguished() {
        val issuedAt = Instant.now().minus(Duration.ofHours(2))
        val claims = JwtClaimsSet.builder()
            .issuer("proov")
            .subject(USER_ID)
            .issuedAt(issuedAt)
            .expiresAt(issuedAt.plus(Duration.ofMinutes(30)))
            .build()
        val expired = jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).tokenValue

        mockMvc.perform(get(PROTECTED_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer $expired"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("EXPIRED_TOKEN"))
    }

    @Test
    fun accessTokenWithoutExpirationIsInvalid() {
        val claims = JwtClaimsSet.builder()
            .issuer("proov")
            .subject(USER_ID)
            .issuedAt(Instant.now())
            .build()
        val token = jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).tokenValue

        mockMvc.perform(get(PROTECTED_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("INVALID_TOKEN"))
    }

    private fun login(provider: String, idToken: String): org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder {
        if (idToken == FORGED_ID_TOKEN) {
            given(socialTokenVerifier.verify(SocialProvider.KAKAO, idToken))
                .willThrow(CustomException(ErrorCode.INVALID_ID_TOKEN))
        } else if (idToken == UNAVAILABLE_ID_TOKEN) {
            given(socialTokenVerifier.verify(SocialProvider.KAKAO, idToken))
                .willThrow(CustomException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE))
        } else {
            val socialId = if (idToken == REGISTERED_ID_TOKEN) SOCIAL_ID else "unknown"
            given(socialTokenVerifier.verify(SocialProvider.KAKAO, idToken))
                .willReturn(VerifiedSocialIdentity(SocialProvider.KAKAO, socialId, "test-kakao"))
        }
        return post("/api/v1/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"provider":"$provider","idToken":"$idToken"}""")
    }

    private fun loginAndGetAccessToken(): String {
        val body = mockMvc.perform(login("KAKAO", REGISTERED_ID_TOKEN)).andReturn().response.contentAsString
        return jsonMapper.readTree(body).path("data").path("tokens").path("accessToken").asString()
    }

    // 운영에 새 권한 정책을 추가하지 않고 필터의 401과 403 분기를 검증하기 위한 테스트 전용 체인이다.
    @TestConfiguration(proxyBeanMethods = false)
    class AuthorizationProbeConfiguration {
        @Bean
        @Order(0)
        fun authorizationProbeFilterChain(
            http: HttpSecurity,
            jwtAuthenticationEntryPoint: JwtAuthenticationEntryPoint,
            jwtAccessDeniedHandler: JwtAccessDeniedHandler,
        ): SecurityFilterChain {
            http.securityMatcher("/test/admin")
            http {
                csrf { disable() }
                sessionManagement { sessionCreationPolicy = SessionCreationPolicy.STATELESS }
                authorizeHttpRequests {
                    authorize(anyRequest, hasAuthority("SCOPE_admin"))
                }
                oauth2ResourceServer {
                    jwt { }
                    authenticationEntryPoint = jwtAuthenticationEntryPoint
                }
                exceptionHandling {
                    authenticationEntryPoint = jwtAuthenticationEntryPoint
                    accessDeniedHandler = jwtAccessDeniedHandler
                }
            }
            return http.build()
        }
    }

    companion object {
        private const val USER_ID = "0ABCDEFGHJKMN"
        private const val SOCIAL_ID = "kakao-user"
        private const val REGISTERED_ID_TOKEN = "registered-id-token"
        private const val UNREGISTERED_ID_TOKEN = "unregistered-id-token"
        private const val FORGED_ID_TOKEN = "forged-id-token"
        private const val UNAVAILABLE_ID_TOKEN = "unavailable-id-token"
        private const val PROTECTED_PATH = "/test/me"
    }
}

@RestController
class AuthenticatedProbeController {
    @GetMapping("/test/me")
    fun me(@AuthenticationPrincipal jwt: Jwt): Map<String, String> = mapOf("userId" to jwt.subject.orEmpty())
}
