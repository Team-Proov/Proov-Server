package proov.domain.auth.controller

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jwt.JWTClaimsSet
import com.ninjasquad.springmockk.MockkBean
import io.kotest.assertions.assertSoftly
import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotBeBlank
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.RequestEntity
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestOperations
import proov.IntegrationSpec
import proov.domain.user.enums.SocialProvider
import proov.domain.user.repository.UserRepository
import proov.fixtures.OidcTokenFixture
import proov.fixtures.loginRequestFixture
import proov.fixtures.userFixture
import proov.global.exception.ErrorCode
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.Date

@ApplyExtension(SpringExtension::class)
class AuthControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val userRepository: UserRepository,
    @Autowired private val jwtDecoder: JwtDecoder,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val jsonMapper: JsonMapper,
) : IntegrationSpec() {

    @field:MockkBean(name = "oidcRestOperations")
    private lateinit var restOperations: RestOperations

    private val tokens = OidcTokenFixture()

    init {
        beforeTest {
            userRepository.deleteAllInBatch()
            clearMocks(restOperations)
            every { restOperations.exchange(any<RequestEntity<*>>(), String::class.java) } answers {
                // 테스트 트랜잭션으로 외부 호출을 감싸 운영에서의 경계를 가리지 않는다.
                TransactionSynchronizationManager.isActualTransactionActive() shouldBe false
                ResponseEntity.ok(tokens.publicKeys)
            }
        }

        context("POST /api/v1/auth/login") {
            context("등록된 회원") {
                SocialProvider.entries.forEach { provider ->
                    test("${provider.name} 계정으로 로그인하면 회원 IDX를 담은 Access Token을 반환한다") {
                        // given
                        val user = userRepository.saveAndFlush(userFixture(provider))
                        val request = loginRequestFixture(tokens.idToken(provider), provider.name)

                        // when
                        val response = login(request)

                        // then
                        val body = jsonMapper.readTree(response.contentAsString)
                        val data = body.path("data").path("tokens")
                        val accessToken = jwtDecoder.decode(data.path("accessToken").asString())
                        assertSoftly {
                            response.status shouldBe HttpStatus.OK.value()
                            body.path("code").asString() shouldBe "OK"
                            user.id.length shouldBe 13
                            accessToken.subject shouldBe user.id
                            accessToken.getClaimAsString("iss") shouldBe "proov"
                            accessToken.expiresAt?.epochSecond shouldBe Instant.parse(data.path("accessTokenExpiresAt").asString()).epochSecond
                            userRepository.count() shouldBe 1L
                        }
                    }
                }

                test("provider를 소문자로 보내도 로그인한다") {
                    // given
                    userRepository.saveAndFlush(userFixture())
                    val request = loginRequestFixture(tokens.idToken(), provider = "kakao")

                    // when
                    val response = login(request)

                    // then
                    response.status shouldBe HttpStatus.OK.value()
                }

                test("이전 Access Token이 헤더에 남아 있어도 새 로그인을 진행한다") {
                    // given
                    userRepository.saveAndFlush(userFixture())
                    val request = loginRequestFixture(tokens.idToken())

                    // when
                    val response = login(request, authorization = "Bearer not-a-jwt")

                    // then
                    response.status shouldBe HttpStatus.OK.value()
                }

                test("Google의 스킴 없는 issuer도 공식 발급자로 인정한다") {
                    // given
                    userRepository.saveAndFlush(userFixture(SocialProvider.GOOGLE))
                    val idToken = tokens.idToken(SocialProvider.GOOGLE) { issuer("accounts.google.com") }

                    // when
                    val response = login(loginRequestFixture(idToken, provider = "GOOGLE"))

                    // then
                    response.status shouldBe HttpStatus.OK.value()
                }

                test("조회한 공개키를 다음 로그인에서 재사용한다") {
                    // given
                    userRepository.saveAndFlush(userFixture())
                    val request = loginRequestFixture(tokens.idToken())
                    login(request).status shouldBe HttpStatus.OK.value()
                    clearMocks(restOperations, answers = false)

                    // when
                    val response = login(request)

                    // then
                    response.status shouldBe HttpStatus.OK.value()
                    verify(exactly = 0) { restOperations.exchange(any<RequestEntity<*>>(), String::class.java) }
                }
            }

            context("가입하지 않은 계정") {
                test("미가입 여부만 반환하고 회원은 아직 생성하지 않는다") {
                    // given
                    val request = loginRequestFixture(tokens.idToken(socialId = "new-social-user"))

                    // when
                    val response = login(request)

                    // then
                    val data = jsonMapper.readTree(response.contentAsString).path("data")
                    response.status shouldBe HttpStatus.OK.value()
                    data.path("isCompletedSignUp").asBoolean() shouldBe false
                    data.has("signupToken") shouldBe false
                    userRepository.count() shouldBe 0L
                }
            }

            context("ID 토큰 검증 실패") {
                val invalidClaims: Map<String, JWTClaimsSet.Builder.() -> Unit> = linkedMapOf(
                    "다른 앱의 audience" to { audience("another-client") },
                    "우리 앱과 다른 앱이 섞인 audience" to { audience(listOf("integration-client", "another-client")) },
                    "다른 서비스의 issuer" to { issuer("https://another.example") },
                    "만료된 exp" to { expirationTime(Date.from(Instant.now().minusSeconds(3600))) },
                    "누락된 exp" to { expirationTime(null) },
                    "누락된 iat" to { issueTime(null) },
                    "누락된 issuer" to { issuer(null) },
                    "누락된 audience" to { audience(emptyList()) },
                    "누락된 sub" to { subject(null) },
                    "공백인 sub" to { subject(" ") },
                )
                invalidClaims.forEach { (name, customize) ->
                    test("${name}를 가진 토큰이면 401 INVALID_ID_TOKEN을 반환한다") {
                        // given
                        val request = loginRequestFixture(tokens.idToken(customize = customize))

                        // when
                        val response = login(request)

                        // then
                        assertError(response, ErrorCode.INVALID_ID_TOKEN)
                    }
                }

                test("JWT 형식이 아니면 401 INVALID_ID_TOKEN을 반환한다") {
                    val response = login(loginRequestFixture("not-a-jwt"))

                    assertError(response, ErrorCode.INVALID_ID_TOKEN)
                }

                test("서명이 위조됐으면 401 INVALID_ID_TOKEN을 반환한다") {
                    val response = login(loginRequestFixture(tokens.invalidSignatureToken()))

                    assertError(response, ErrorCode.INVALID_ID_TOKEN)
                }

                test("허용하지 않은 서명 알고리즘이면 401 INVALID_ID_TOKEN을 반환한다") {
                    val response = login(loginRequestFixture(tokens.idToken(algorithm = JWSAlgorithm.RS512)))

                    assertError(response, ErrorCode.INVALID_ID_TOKEN)
                }
            }

            context("공개키 서버 장애") {
                test("토큰 오류와 구분해 503 SOCIAL_LOGIN_UNAVAILABLE을 반환한다") {
                    // given
                    every { restOperations.exchange(any<RequestEntity<*>>(), String::class.java) } throws
                        ResourceAccessException("public key server unavailable")
                    val request = loginRequestFixture(tokens.unknownKeyToken())

                    // when
                    val response = login(request)

                    // then
                    assertError(response, ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
                }
            }

            context("잘못된 요청 본문") {
                val invalidBodies = linkedMapOf<String, Any>(
                    "모든 필드 누락" to emptyMap<String, String>(),
                    "provider가 null" to mapOf("provider" to null, "idToken" to "x"),
                    "provider가 공백" to mapOf("provider" to " ", "idToken" to "x"),
                    "지원하지 않는 provider" to mapOf("provider" to "NAVER", "idToken" to "x"),
                    "idToken 누락" to mapOf("provider" to "KAKAO"),
                    "idToken이 null" to mapOf("provider" to "KAKAO", "idToken" to null),
                    "idToken이 공백" to mapOf("provider" to "KAKAO", "idToken" to " "),
                    "idToken 길이 초과" to mapOf("provider" to "KAKAO", "idToken" to "x".repeat(16_385)),
                )
                invalidBodies.forEach { (name, request) ->
                    test("${name}이면 400 INVALID_INPUT을 반환한다") {
                        val response = login(request)

                        assertError(response, ErrorCode.INVALID_INPUT)
                    }
                }
            }
        }

        context("API 문서와 DB 설정") {
            test("Swagger는 검증에 사용하는 enum 목록과 필수값을 표시한다") {
                val response = mockMvc.get("/v3/api-docs").andReturn().response
                val paths = jsonMapper.readTree(response.contentAsString).path("paths")
                val schema = jsonMapper.readTree(response.contentAsString)
                    .path("components").path("schemas").path("LoginRequest")

                assertSoftly {
                    response.status shouldBe HttpStatus.OK.value()
                    schema.path("properties").path("provider").path("enum").toList().map { it.asString() }
                        .shouldContainExactlyInAnyOrder("APPLE", "KAKAO", "GOOGLE")
                    paths.path("/api/v1/auth/signup").has("post") shouldBe true
                    paths.has("/api/v1/users") shouldBe false
                    schema.path("required").toList().map { it.asString() }
                        .shouldContainExactlyInAnyOrder("provider", "idToken")
                }
            }

            test("DB 연결 시간대는 UTC다") {
                jdbcTemplate.queryForObject("show timezone", String::class.java) shouldBe "UTC"
            }
        }
    }

    private fun login(
        request: Any,
        authorization: String? = null,
    ): MockHttpServletResponse {
        return mockMvc.post("/api/v1/auth/login") {
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(request)
            if (authorization != null) header(HttpHeaders.AUTHORIZATION, authorization)
        }.andReturn().response
    }

    private fun assertError(
        response: MockHttpServletResponse,
        errorCode: ErrorCode,
    ) {
        val body = jsonMapper.readTree(response.contentAsString)
        assertSoftly {
            response.status shouldBe errorCode.status.value()
            body.path("status").asInt() shouldBe errorCode.status.value()
            body.path("code").asString() shouldBe errorCode.code
            body.path("message").asString().shouldNotBeBlank()
        }
    }
}
