package proov.domain.auth

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.ninjasquad.springmockk.MockkBean
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.clearMocks
import io.mockk.every
import org.hamcrest.Matchers.containsInAnyOrder
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.core.annotation.Order
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.RequestEntity
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.security.web.SecurityFilterChain
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestOperations
import proov.TestcontainersConfiguration
import proov.domain.auth.oidc.OidcProvider
import proov.domain.user.enums.SocialProvider
import proov.global.auth.jwt.handler.JwtAccessDeniedHandler
import proov.global.auth.jwt.handler.JwtAuthenticationEntryPoint
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.Date
import java.util.UUID

@SpringBootTest(properties = [
    "proov.oauth.apple.client-ids=integration-client",
    "proov.oauth.kakao.client-ids=integration-client",
    "proov.oauth.google.client-ids=integration-client",
    "spring.flyway.enabled=true",
    "spring.flyway.baseline-on-migrate=true",
    "spring.jpa.hibernate.ddl-auto=validate",
])
@AutoConfigureMockMvc
@ApplyExtension(SpringExtension::class)
@Import(TestcontainersConfiguration::class, AuthIntegrationTests.AuthorizationProbeConfiguration::class)
class AuthIntegrationTests(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val jwtEncoder: JwtEncoder,
    @Autowired private val jsonMapper: JsonMapper,
) : DescribeSpec() {

    @field:MockkBean(name = "oidcRestOperations")
    private lateinit var restOperations: RestOperations

    private val signingKey = RSAKeyGenerator(2048).keyID("integration-key").generate()

    init {
        beforeSpec {
            // 실제 배포 경로인 Flyway 실행과 JPA validate가 끝난 뒤 기존 회원 보존을 확인한다.
            jdbcTemplate.queryForObject("select social_id from users where id = '0ABCDEFGHJKM0'", String::class.java) shouldBe "legacy-social"
            jdbcTemplate.queryForObject("show timezone", String::class.java) shouldBe "UTC"
        }

        beforeTest {
            jdbcTemplate.update("delete from login_challenges")
            jdbcTemplate.update("delete from refresh_tokens")
            jdbcTemplate.update("delete from users")
            registerUser(SocialProvider.KAKAO, USER_ID)
            clearMocks(restOperations)
            every { restOperations.exchange(any<RequestEntity<*>>(), String::class.java) } returns
                ResponseEntity.ok(JWKSet(signingKey.toPublicJWK()).toString())
        }

        describe("소셜 로그인 시도 발급") {
            it("제공자별로 일회용 로그인 토큰과 nonce를 발급한다") {
                for (provider in SocialProvider.entries) {
                    mockMvc.perform(post(CHALLENGE_PATH).contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(mapOf("provider" to provider.name))))
                        .andExpect(status().isOk)
                        .andExpect(jsonPath("$.data.loginToken").isNotEmpty)
                        .andExpect(jsonPath("$.data.nonce").isNotEmpty)
                        .andExpect(jsonPath("$.data.expiresAt").isNotEmpty)
                }
            }

            it("지원하지 않는 제공자는 400을 반환한다") {
                mockMvc.perform(post(CHALLENGE_PATH).contentType(MediaType.APPLICATION_JSON)
                    .content("""{"provider":"NAVER"}"""))
                    .andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
            }
        }

        describe("소셜 로그인") {
            it("Apple, Kakao와 Google의 서명 및 nonce를 확인하고 우리 토큰을 발급한다") {
                for ((index, provider) in SocialProvider.entries.withIndex()) {
                    if (provider != SocialProvider.KAKAO) registerUser(provider, OTHER_USER_IDS[index])
                    val attempt = issueAttempt(provider)
                    mockMvc.perform(loginRequest(attempt, idToken(provider, attempt.nonce)))
                        .andExpect(status().isOk)
                        .andExpect(jsonPath("$.data.accessToken").isNotEmpty)
                        .andExpect(jsonPath("$.data.accessTokenExpiresAt").isNotEmpty)
                }
            }

            it("소문자 제공자와 오래된 Bearer 헤더가 있어도 로그인한다") {
                val attempt = issueAttempt()
                mockMvc.perform(loginRequest(attempt, idToken(nonce = attempt.nonce), providerName = "kakao")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
                    .andExpect(status().isOk)
            }

            it("미가입 계정은 회원을 만들지 않고 404를 반환한다") {
                val attempt = issueAttempt()
                mockMvc.perform(loginRequest(attempt, idToken(nonce = attempt.nonce, subject = "unknown-user")))
                    .andExpect(status().isNotFound)
                    .andExpect(jsonPath("$.code").value("SIGNUP_REQUIRED"))
            }

            it("다른 앱이나 발급자의 ID 토큰은 거절한다") {
                for (tokenKind in listOf("audience", "issuer")) {
                    val attempt = issueAttempt()
                    val token = idToken(nonce = attempt.nonce,
                        audience = if (tokenKind == "audience") "other-client" else CLIENT_ID,
                        issuer = if (tokenKind == "issuer") "https://other.example" else null)
                    assertLoginError(attempt, token, "INVALID_ID_TOKEN")
                }
            }

            it("만료 또는 필수 클레임 누락을 거절한다") {
                for (tokenKind in listOf("expired", "no-exp", "no-iat", "no-sub", "blank-sub")) {
                    val attempt = issueAttempt()
                    val token = idToken(nonce = attempt.nonce,
                        expiresAt = if (tokenKind == "expired") Instant.now().minusSeconds(3600) else Instant.now().plusSeconds(3600),
                        includeExpiration = tokenKind != "no-exp", includeIssuedAt = tokenKind != "no-iat",
                        subject = when (tokenKind) { "no-sub" -> null; "blank-sub" -> " "; else -> SOCIAL_ID })
                    assertLoginError(attempt, token, "INVALID_ID_TOKEN")
                }
            }

            it("형식이나 서명이 잘못된 토큰을 거절한다") {
                val malformedAttempt = issueAttempt()
                assertLoginError(malformedAttempt, "not-a-jwt", "INVALID_ID_TOKEN")

                val forgedAttempt = issueAttempt()
                val otherKey = RSAKeyGenerator(2048).keyID(signingKey.keyID).generate()
                assertLoginError(forgedAttempt, idToken(nonce = forgedAttempt.nonce, key = otherKey), "INVALID_ID_TOKEN")
            }

            it("nonce가 없거나 다른 로그인 시도의 nonce면 거절한다") {
                for (nonce in listOf(null, "another-login-nonce")) {
                    val attempt = issueAttempt()
                    assertLoginError(attempt, idToken(nonce = nonce), "INVALID_ID_TOKEN")
                }
            }

            it("사용한 로그인 시도와 다른 제공자의 시도를 거절한다") {
                val attempt = issueAttempt()
                val token = idToken(nonce = attempt.nonce)
                mockMvc.perform(loginRequest(attempt, token)).andExpect(status().isOk)
                assertLoginError(attempt, token, "LOGIN_ATTEMPT_INVALID")

                val appleAttempt = issueAttempt(SocialProvider.APPLE)
                assertLoginError(appleAttempt, idToken(nonce = appleAttempt.nonce), "LOGIN_ATTEMPT_INVALID", providerName = "KAKAO")
            }

            it("검증 전에 만료된 로그인 시도를 거절한다") {
                val attempt = issueAttempt()
                jdbcTemplate.update("update login_challenges set expires_at = now() - interval '1 minute'")
                assertLoginError(attempt, idToken(nonce = attempt.nonce), "LOGIN_ATTEMPT_INVALID")
            }

            it("동시에 같은 시도를 제출해도 한 요청만 성공한다") {
                val attempt = issueAttempt()
                val token = idToken(nonce = attempt.nonce)
                val executor = java.util.concurrent.Executors.newFixedThreadPool(2)
                try {
                    val results = (1..2).map {
                        executor.submit<Int> { mockMvc.perform(loginRequest(attempt, token)).andReturn().response.status }
                    }.map { it.get() }.sorted()
                    results.shouldContainExactly(listOf(200, 401))
                } finally {
                    executor.shutdownNow()
                }
            }

            it("공개키 조회 장애는 잘못된 토큰이 아닌 503으로 응답한다") {
                val attempt = issueAttempt()
                val unknownKey = RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate()
                every { restOperations.exchange(any<RequestEntity<*>>(), String::class.java) } throws ResourceAccessException("unavailable")
                mockMvc.perform(loginRequest(attempt, idToken(nonce = attempt.nonce, key = unknownKey)))
                    .andExpect(status().isServiceUnavailable)
                    .andExpect(jsonPath("$.code").value("SOCIAL_LOGIN_UNAVAILABLE"))
            }

            it("필수값의 누락, null과 공백을 400으로 처리한다") {
                for (body in listOf("""{}""", """{"provider":null,"idToken":"x","loginToken":"x"}""",
                    """{"provider":"KAKAO","idToken":" ","loginToken":"x"}""")) {
                    mockMvc.perform(post(LOGIN_PATH).contentType(MediaType.APPLICATION_JSON).content(body))
                        .andExpect(status().isBadRequest)
                        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                }
            }

            it("Swagger는 DTO에 목록을 중복 선언하지 않아도 enum과 필수값을 표시한다") {
                mockMvc.perform(get("/v3/api-docs"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.components.schemas.LoginRequest.properties.provider.enum",
                        containsInAnyOrder("APPLE", "KAKAO", "GOOGLE")))
                    .andExpect(jsonPath("$.components.schemas.LoginRequest.required",
                        containsInAnyOrder("provider", "idToken", "loginToken")))
            }
        }

        describe("보호 API 인증") {
            it("우리 Access Token으로 회원을 식별한다") {
                mockMvc.perform(get("/test/me").header(HttpHeaders.AUTHORIZATION, "Bearer ${accessToken()}"))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.userId").value(USER_ID))
            }

            it("토큰 부재와 잘못된 토큰을 다른 401 코드로 응답한다") {
                mockMvc.perform(get("/test/me")).andExpect(status().isUnauthorized)
                    .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                mockMvc.perform(get("/test/me").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
                    .andExpect(status().isUnauthorized).andExpect(jsonPath("$.code").value("INVALID_TOKEN"))
            }

            it("만료된 Access Token과 exp가 없는 토큰을 구분한다") {
                for (includeExpiration in listOf(true, false)) {
                    val claims = JwtClaimsSet.builder().issuer("proov").subject(USER_ID)
                        .issuedAt(Instant.now().minusSeconds(7200))
                        .apply { if (includeExpiration) expiresAt(Instant.now().minusSeconds(3600)) }.build()
                    val token = jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).tokenValue
                    mockMvc.perform(get("/test/me").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
                        .andExpect(status().isUnauthorized)
                        .andExpect(jsonPath("$.code").value(if (includeExpiration) "EXPIRED_TOKEN" else "INVALID_TOKEN"))
                }
            }

            it("인증됐지만 권한이 부족하면 403, 미인증이면 401을 반환한다") {
                mockMvc.perform(get("/test/admin").with(jwt().authorities(SimpleGrantedAuthority("SCOPE_member"))))
                    .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("FORBIDDEN"))
                mockMvc.perform(get("/test/admin")).andExpect(status().isUnauthorized)
                    .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
            }
        }
    }

    private fun issueAttempt(
        provider: SocialProvider = SocialProvider.KAKAO,
    ): Attempt {
        val body = mockMvc.perform(post(CHALLENGE_PATH).contentType(MediaType.APPLICATION_JSON)
            .content(jsonMapper.writeValueAsString(mapOf("provider" to provider.name))))
            .andExpect(status().isOk).andReturn().response.contentAsString
        val data = jsonMapper.readTree(body).path("data")
        return Attempt(provider, data.path("loginToken").asString(), data.path("nonce").asString())
    }

    private fun loginRequest(
        attempt: Attempt,
        idToken: String,
        providerName: String = attempt.provider.name,
    ): org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder {
        return post(LOGIN_PATH).contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(
            mapOf("provider" to providerName, "idToken" to idToken, "loginToken" to attempt.loginToken),
        ))
    }

    private fun assertLoginError(
        attempt: Attempt,
        token: String,
        errorCode: String,
        providerName: String = attempt.provider.name,
    ) {
        mockMvc.perform(loginRequest(attempt, token, providerName)).andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value(errorCode))
    }

    private fun accessToken(): String {
        val attempt = issueAttempt()
        val body = mockMvc.perform(loginRequest(attempt, idToken(nonce = attempt.nonce)))
            .andExpect(status().isOk).andReturn().response.contentAsString
        return jsonMapper.readTree(body).path("data").path("accessToken").asString()
    }

    private fun registerUser(
        provider: SocialProvider,
        userId: String,
    ) {
        jdbcTemplate.update("insert into users (id, social_provider, social_id, created_at, updated_at) values (?, ?, ?, now(), now())",
            userId, provider.name, SOCIAL_ID)
    }

    private fun idToken(
        provider: SocialProvider = SocialProvider.KAKAO,
        nonce: String?,
        audience: String = CLIENT_ID,
        issuer: String? = null,
        expiresAt: Instant = Instant.now().plusSeconds(3600),
        includeExpiration: Boolean = true,
        includeIssuedAt: Boolean = true,
        subject: String? = SOCIAL_ID,
        key: RSAKey = signingKey,
    ): String {
        val metadata = OidcProvider.entries.first { it.socialProvider == provider }
        val claims = JWTClaimsSet.Builder().issuer(issuer ?: metadata.issuers.first()).audience(audience)
            .subject(subject).claim("nonce", nonce).apply {
                if (includeIssuedAt) issueTime(Date.from(Instant.now().minusSeconds(60)))
                if (includeExpiration) expirationTime(Date.from(expiresAt))
            }.build()
        return SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.keyID).build(), claims)
            .apply { sign(RSASSASigner(key)) }.serialize()
    }

    private class Attempt(
        val provider: SocialProvider,
        val loginToken: String,
        val nonce: String,
    )

    // 실제 운영 권한을 추가하지 않고 401과 403을 요청 수준에서 구분하기 위한 테스트 전용 체인이다.
    @TestConfiguration(proxyBeanMethods = false)
    class AuthorizationProbeConfiguration {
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
                authorizeHttpRequests { authorize(anyRequest, hasAuthority("SCOPE_admin")) }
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

    companion object {
        private const val LOGIN_PATH = "/api/v1/auth/login"
        private const val CHALLENGE_PATH = "/api/v1/auth/challenges"
        private const val CLIENT_ID = "integration-client"
        private const val SOCIAL_ID = "social-user"
        private const val USER_ID = "0ABCDEFGHJKMN"
        private val OTHER_USER_IDS = listOf("0ABCDEFGHJKMP", "0ABCDEFGHJKMQ", "0ABCDEFGHJKMR")
    }
}

@RestController
class AuthenticatedProbeController {
    @GetMapping("/test/me")
    fun me(
        @AuthenticationPrincipal jwt: Jwt,
    ): Map<String, String> {
        return mapOf("userId" to jwt.subject.orEmpty())
    }
}
