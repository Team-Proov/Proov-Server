package proov.domain.auth.controller

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.crypto.ECDSAVerifier
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.ninjasquad.springmockk.MockkBean
import com.ninjasquad.springmockk.MockkSpyBean
import io.hypersistence.tsid.TSID
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldHaveLength
import io.kotest.matchers.string.shouldNotBeBlank
import io.kotest.matchers.string.shouldNotContain
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
import jakarta.validation.Validator
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.reset
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.InvalidDataAccessResourceUsageException
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.RequestEntity
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.transaction.TransactionSystemException
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.util.MultiValueMap
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestOperations
import proov.common.IntegrationSpec
import proov.config.AdjustableClock
import proov.config.AdjustableClockConfig
import proov.config.TestOAuthCredentials
import proov.domain.auth.client.AppleOAuthClient
import proov.domain.auth.client.KakaoOAuthClient
import proov.domain.auth.component.RandomTokenGenerator
import proov.domain.auth.component.SocialUnlinkProcessor
import proov.domain.auth.dto.TokenRefreshResult
import proov.domain.auth.dto.request.LoginRequest
import proov.domain.auth.dto.request.SignUpRequest
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.entity.LoginAttempt
import proov.domain.auth.entity.RefreshToken
import proov.domain.auth.entity.SocialUnlinkTask
import proov.domain.auth.enums.RevocationStatus
import proov.domain.auth.enums.UnlinkTaskStatus
import proov.domain.auth.repository.LoginAttemptRepository
import proov.domain.auth.repository.RefreshTokenRepository
import proov.domain.auth.repository.SocialCredentialRepository
import proov.domain.auth.repository.SocialUnlinkTaskRepository
import proov.domain.auth.scheduler.RefreshTokenScheduler
import proov.domain.auth.scheduler.SocialUnlinkScheduler
import proov.domain.auth.service.RefreshTokenService
import proov.domain.auth.service.SocialUnlinkService
import proov.domain.user.enums.SocialProvider
import proov.domain.user.repository.UserRepository
import proov.domain.user.service.UserService
import proov.fixtures.OidcTokenFixture
import proov.fixtures.UNISSUED_LOGIN_TOKEN
import proov.fixtures.loginRequestFixture
import proov.fixtures.signUpRequestFixture
import proov.fixtures.userFixture
import proov.global.auth.jwt.components.AccessTokenGenerator
import proov.global.config.OAuthProperties
import proov.global.exception.ErrorCode
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.nio.charset.StandardCharsets
import java.sql.SQLException
import java.sql.SQLTransientConnectionException
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class)
class AuthControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jwtDecoder: JwtDecoder,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val userService: UserService,
    @Autowired private val refreshTokenScheduler: RefreshTokenScheduler,
    @Autowired private val socialUnlinkScheduler: SocialUnlinkScheduler,
    @Autowired private val socialUnlinkProcessor: SocialUnlinkProcessor,
    @Autowired private val socialUnlinkService: SocialUnlinkService,
    @Autowired private val socialUnlinkTaskRepository: SocialUnlinkTaskRepository,
    @Autowired private val socialCredentialRepository: SocialCredentialRepository,
    @Autowired private val validator: Validator,
    @Autowired private val refreshTokenService: RefreshTokenService,
    @Autowired private val clock: AdjustableClock,
) : IntegrationSpec() {

    @field:MockitoSpyBean
    private lateinit var userRepository: UserRepository

    @field:MockitoSpyBean
    private lateinit var refreshTokenRepository: RefreshTokenRepository

    @field:MockitoSpyBean
    private lateinit var loginAttemptRepository: LoginAttemptRepository

    @field:MockkBean(name = "oidcRestOperations")
    private lateinit var restOperations: RestOperations

    private val tokens = OidcTokenFixture()

    @field:MockkSpyBean
    private lateinit var accessTokenGenerator: AccessTokenGenerator

    init {
        beforeTest {
            clearMocks(accessTokenGenerator)
            clock.reset()
            clearMocks(restOperations)
            every {
                restOperations.exchange(
                    any<RequestEntity<*>>(),
                    String::class.java,
                )
            } answers {
                // 테스트 트랜잭션으로 외부 호출을 감싸 운영에서의 경계를 가리지 않는다.
                TransactionSynchronizationManager.isActualTransactionActive() shouldBe false
                ResponseEntity.ok(tokens.publicKeys)
            }

            // Apple 로그인과 가입은 인가 코드를 교환한다. 기본 응답은 fixture의 기본 계정으로 두고 필요한 테스트만 바꾼다.
            every { restOperations.postForObject(AppleOAuthClient.TOKEN_ENDPOINT, any(), JsonNode::class.java) } answers {
                TransactionSynchronizationManager.isActualTransactionActive() shouldBe false
                appleTokenResponse("social-user")
            }
        }

        context("POST /api/v1/auth/login") {
            context("등록된 회원") {
                SocialProvider.entries.forEach { provider ->
                    test("${provider.name} 계정으로 로그인하면 회원 IDX를 담은 Access Token을 반환한다") {
                        // given
                        val user = userRepository.saveAndFlush(userFixture(provider))
                        val request = loginRequestWithAttempt(provider)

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
                            accessToken.expiresAt shouldBe Instant.parse(data.path("accessTokenExpiresAt").asString())
                            userRepository.count() shouldBe 1L
                        }
                    }
                }

                test("provider를 소문자로 보내도 로그인한다") {
                    // given
                    userRepository.saveAndFlush(userFixture())
                    val request = loginRequestWithAttempt(providerValue = "kakao")

                    // when
                    val response = login(request)

                    // then
                    response.status shouldBe HttpStatus.OK.value()
                }

                test("이전 Access Token이 헤더에 남아 있어도 새 로그인을 진행한다") {
                    // given
                    userRepository.saveAndFlush(userFixture())
                    val request = loginRequestWithAttempt()

                    // when
                    val response = login(
                        request,
                        authorization = "Bearer not-a-jwt",
                    )

                    // then
                    response.status shouldBe HttpStatus.OK.value()
                }

                test("Google의 스킴 없는 issuer도 공식 발급자로 인정한다") {
                    // given
                    userRepository.saveAndFlush(userFixture(SocialProvider.GOOGLE))
                    val request = loginRequestWithAttempt(SocialProvider.GOOGLE) { issuer("accounts.google.com") }

                    // when
                    val response = login(request)

                    // then
                    response.status shouldBe HttpStatus.OK.value()
                }

                test("조회한 공개키를 다음 로그인에서 재사용한다") {
                    // given
                    userRepository.saveAndFlush(userFixture())
                    login(loginRequestWithAttempt()).status shouldBe HttpStatus.OK.value()
                    clearMocks(
                        restOperations,
                        answers = false,
                    )

                    // when
                    val response = login(loginRequestWithAttempt())

                    // then
                    response.status shouldBe HttpStatus.OK.value()
                    verify(exactly = 0) {
                        restOperations.exchange(
                            any<RequestEntity<*>>(),
                            String::class.java,
                        )
                    }
                }
            }

            context("가입하지 않은 계정") {
                test("미가입 여부만 반환하고 회원은 아직 생성하지 않는다") {
                    // given
                    val request = loginRequestWithAttempt(socialId = "new-social-user")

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
                    "우리 앱과 다른 앱이 섞인 audience" to {
                        audience(
                            listOf("integration-client", "another-client"),
                        )
                    },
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
                        val request = loginRequestWithAttempt(customize = customize)

                        // when
                        val response = login(request)

                        // then
                        assertError(response, ErrorCode.INVALID_ID_TOKEN)
                    }
                }

                test("JWT 형식이 아니면 401 INVALID_ID_TOKEN을 반환한다") {
                    val response = login(loginRequestWithAttempt(idToken = "not-a-jwt"))

                    assertError(response, ErrorCode.INVALID_ID_TOKEN)
                }

                test("서명이 위조됐으면 401 INVALID_ID_TOKEN을 반환한다") {
                    val response = login(loginRequestWithAttempt(idToken = tokens.invalidSignatureToken()))

                    assertError(response, ErrorCode.INVALID_ID_TOKEN)
                }

                test("허용하지 않은 서명 알고리즘이면 401 INVALID_ID_TOKEN을 반환한다") {
                    val response = login(loginRequestWithAttempt(algorithm = JWSAlgorithm.RS512))

                    assertError(response, ErrorCode.INVALID_ID_TOKEN)
                }
            }

            context("공개키 서버 장애") {
                test("토큰 오류와 구분해 503 SOCIAL_LOGIN_UNAVAILABLE을 반환한다") {
                    // given
                    every {
                        restOperations.exchange(
                            any<RequestEntity<*>>(),
                            String::class.java,
                        )
                    } throws
                        ResourceAccessException("public key server unavailable")
                    val request = loginRequestWithAttempt(idToken = tokens.unknownKeyToken())

                    // when
                    val response = login(request)

                    // then
                    assertError(response, ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
                }
            }

            context("잘못된 요청 본문") {
                val invalidBodies = linkedMapOf<String, Any>(
                    "모든 필드 누락" to emptyMap<String, String>(),
                    "provider가 null" to mapOf(
                        "provider" to null,
                        "idToken" to "x",
                    ),
                    "provider가 공백" to mapOf(
                        "provider" to " ",
                        "idToken" to "x",
                    ),
                    "지원하지 않는 provider" to mapOf(
                        "provider" to "NAVER",
                        "idToken" to "x",
                    ),
                    "idToken 누락" to mapOf("provider" to "KAKAO"),
                    "idToken이 null" to mapOf(
                        "provider" to "KAKAO",
                        "idToken" to null,
                    ),
                    "idToken이 공백" to mapOf(
                        "provider" to "KAKAO",
                        "idToken" to " ",
                    ),
                    "idToken 길이 초과" to mapOf(
                        "provider" to "KAKAO",
                        "idToken" to "x".repeat(16_385),
                    ),
                )
                invalidBodies.forEach { (name, request) ->
                    test("${name}이면 400 INVALID_INPUT을 반환한다") {
                        // loginToken은 형식에 맞는 값을 채워, 이름에 적은 필드 때문에 거절되는지 확인한다.
                        val response = login((request as Map<*, *>) + ("loginToken" to UNISSUED_LOGIN_TOKEN))

                        assertError(response, ErrorCode.INVALID_INPUT)
                    }
                }

                val invalidLoginTokens = linkedMapOf<String, Map<String, String?>>(
                    "loginToken 누락" to emptyMap(),
                    "loginToken이 null" to mapOf("loginToken" to null),
                    "loginToken이 공백" to mapOf("loginToken" to " "),
                    "loginToken 길이 초과" to mapOf("loginToken" to "x".repeat(129)),
                )
                invalidLoginTokens.forEach { (name, loginToken) ->
                    test("${name}이면 400 INVALID_INPUT을 반환한다") {
                        val request = mapOf("provider" to "KAKAO", "idToken" to tokens.idToken()) + loginToken

                        assertError(login(request), ErrorCode.INVALID_INPUT)
                    }
                }
            }
        }

        context("API 문서와 DB 설정") {
            test("Swagger는 검증에 사용하는 enum 목록과 필수값을 표시한다") {
                val response = mockMvc.get("/v3/api-docs").andReturn().response
                val paths = jsonMapper.readTree(response.contentAsString).path("paths")
                val schemas = jsonMapper.readTree(response.contentAsString).path("components").path("schemas")
                val schema = schemas.path("LoginRequest")

                assertSoftly {
                    response.status shouldBe HttpStatus.OK.value()
                    schema.path("properties").path("provider").path("enum").toList().map { it.asString() }
                        .shouldContainExactlyInAnyOrder("APPLE", "KAKAO", "GOOGLE")
                    paths.path("/api/v1/auth/sign-up").has("post") shouldBe true
                    paths.has("/api/v1/auth/signup") shouldBe false
                    paths.has("/api/v1/users") shouldBe false
                    schema.path("required").toList().map { it.asString() }
                        .shouldContainExactlyInAnyOrder("provider", "idToken", "loginToken")
                    schemas.path("SignUpRequest").path("required").toList().map { it.asString() }
                        .shouldContainExactlyInAnyOrder("provider", "idToken", "nickname", "loginToken")

                    // 로그인 시작 API는 로그인 없이 호출하는 경로로 문서에 나오고 요청과 응답 필드를 모두 표시한다.
                    val startLoginSecurity = paths.path("/api/v1/auth/login/start").path("post").path("security")
                    startLoginSecurity.isArray shouldBe true
                    startLoginSecurity.isEmpty shouldBe true
                    schemas.path("LoginStartRequest").path("properties").path("provider").path("enum").toList()
                        .map { it.asString() }.shouldContainExactlyInAnyOrder("APPLE", "KAKAO", "GOOGLE")
                    schemas.path("LoginStartResponse").path("properties").properties().map { it.key }
                        .shouldContainExactlyInAnyOrder("loginToken", "nonce", "expiresAt")

                    // 회원탈퇴는 공개 API가 모인 인증 컨트롤러에서 유일하게 Access Token이 필요한 경로로 문서에 나온다.
                    val withdrawalSecurity = paths.path("/api/v1/auth/withdrawal").path("post").path("security")
                    withdrawalSecurity.toList().map { it.has("bearer") } shouldBe listOf(true)
                    schemas.path("WithdrawalRequest").path("properties").path("reason").path("enum").toList()
                        .map { it.asString() }
                        .shouldContainExactlyInAnyOrder("NOT_USING", "VERIFICATION_INCONVENIENT", "FREQUENT_ERRORS", "OTHER")
                    schemas.path("WithdrawalRequest").path("properties").properties().map { it.key }
                        .shouldContainExactlyInAnyOrder("reason", "detail", "confirmed")
                    schemas.path("LoginRequest").path("properties").has("authorizationCode") shouldBe true
                }
            }

            test("DB 연결 시간대는 UTC다") {
                jdbcTemplate.queryForObject(
                    "show timezone",
                    String::class.java,
                ) shouldBe "UTC"
            }
        }

        context("소셜 로그인에서 회원가입으로 이동") {
            test("신규 계정에는 미가입 여부만 반환하고 회원이나 가입 토큰을 만들지 않는다") {
                val response = loginForSignUp(socialRequest("pending-account"))

                assertSoftly {
                    response.status shouldBe 200
                    data(response).path("isCompletedSignUp").asBoolean() shouldBe false
                    data(response).has("tokens") shouldBe false
                    data(response).has("signupToken") shouldBe false
                    data(response).has("signupTokenExpiresAt") shouldBe false
                    userRepository.count() shouldBe 0L
                }
            }

            test("프로필을 만든 회원은 바로 로그인한다") {
                signUpAndGetAccessToken("known-account", "수달")

                val response = loginForSignUp(socialRequest("known-account"))

                response.status shouldBe 200
                data(response).path("isCompletedSignUp").asBoolean() shouldBe true
                data(response).path("tokens").path("accessToken").asString().shouldNotBeBlank()
            }

            test("기존 회원의 토큰 발급이 실패해도 사용한 로그인 시도는 다시 쓸 수 없다") {
                signUpAndGetAccessToken("known-token-failure", "수달")
                val request = socialRequest("known-token-failure")
                every { accessTokenGenerator.generate(any(), any(), any()) } throws IllegalStateException("Token signing failed")

                assertError(loginForSignUp(request), ErrorCode.INTERNAL_SERVER_ERROR)
                assertError(loginForSignUp(request), ErrorCode.LOGIN_ATTEMPT_INVALID)
            }

            test("앱은 로그인에 사용한 소셜 ID 토큰과 loginToken을 닉네임과 함께 다시 제출한다") {
                val loginRequest = socialRequest("same-social-token")
                loginForSignUp(loginRequest).status shouldBe 200

                val response = signUp(
                    signUpRequestFixture(loginRequest, "성실한 수달"),
                )
                val profile = data(me(data(response).path("accessToken").asString()))

                response.status shouldBe 201
                profile.path("id").asString().shouldHaveLength(13)
                profile.path("nickname").asString() shouldBe "성실한 수달"
            }
        }

        context("POST /api/v1/auth/sign-up") {
            test("토큰 발급이 실패하면 회원과 재발급 토큰을 함께 롤백한다") {
                every {
                    accessTokenGenerator.generate(
                        any(),
                        any(),
                        any(),
                    )
                } throws IllegalStateException("Token signing failed")

                assertError(
                    signUp(request("token-failure-account")),
                    ErrorCode.INTERNAL_SERVER_ERROR,
                )
                userRepository.count() shouldBe 0L
                refreshTokenRepository.count() shouldBe 0L
            }

            test("로그인 API를 거치지 않아도 로그인 시작에서 받은 값과 유효한 소셜 토큰을 서버에서 검증하고 가입한다") {
                signUp(request("direct-signup")).status shouldBe 201
                userRepository.count() shouldBe 1L
            }

            test("기존 회원가입 경로에서도 같은 입력을 검증하고 회원을 생성한다") {
                val path = "/api/v1/auth/signup"
                assertError(
                    signUp(emptyMap<String, String>(), path = path),
                    ErrorCode.INVALID_INPUT,
                )
                val response = signUp(
                    request("legacy-signup"),
                    authorization = "Bearer outdated-access-token",
                    path = path,
                )

                response.status shouldBe 201
                data(response).path("accessToken").asString().isNotBlank() shouldBe true
                userRepository.count() shouldBe 1L
            }

            test("오래된 Access Token 헤더가 남아 있어도 본문의 소셜 토큰으로 가입한다") {
                signUp(
                    request("stale-bearer"),
                    "Bearer not-a-jwt",
                ).status shouldBe 201
            }

            test("소셜 ID만 보내고 ID 토큰을 생략하면 거절한다") {
                assertError(
                    signUp(
                        mapOf(
                            "provider" to "KAKAO",
                            "socialId" to "victim",
                            "nickname" to "수달",
                            "loginToken" to UNISSUED_LOGIN_TOKEN,
                        ),
                    ),
                    ErrorCode.INVALID_INPUT,
                )
            }

            test("유효하지 않은 소셜 제공자는 입력 오류로 거절한다") {
                assertError(
                    signUp(
                        mapOf(
                            "provider" to "NAVER",
                            "idToken" to "x",
                            "nickname" to "수달",
                            "loginToken" to UNISSUED_LOGIN_TOKEN,
                        ),
                    ),
                    ErrorCode.INVALID_INPUT,
                )
            }

            test("서명이 다른 소셜 ID 토큰은 거절한다") {
                assertError(
                    signUp(requestWithToken(tokens.invalidSignatureToken())),
                    ErrorCode.INVALID_ID_TOKEN,
                )
                userRepository.count() shouldBe 0L
            }

            test("JWT가 아닌 문자열은 거절한다") {
                assertError(
                    signUp(requestWithToken("not-an-id-token")),
                    ErrorCode.INVALID_ID_TOKEN,
                )
            }

            test("만료된 소셜 ID 토큰으로 가입할 수 없다") {
                val loginRequest = loginRequestWithAttempt { expirationTime(Date.from(Instant.now().minusSeconds(3600))) }

                assertError(
                    signUp(signUpRequestFixture(loginRequest)),
                    ErrorCode.INVALID_ID_TOKEN,
                )
            }

            test("다른 앱의 소셜 ID 토큰은 거절한다") {
                assertError(
                    signUp(signUpRequestFixture(loginRequestWithAttempt { audience("another-client") })),
                    ErrorCode.INVALID_ID_TOKEN,
                )
            }

            test("소셜 제공자와 토큰 발급자가 다르면 거절한다") {
                assertError(
                    signUp(signUpRequestFixture(loginRequestWithAttempt { issuer("https://other.example") })),
                    ErrorCode.INVALID_ID_TOKEN,
                )
            }

            test("우리 Access Token은 소셜 ID 토큰으로 사용할 수 없다") {
                assertError(
                    signUp(
                        requestWithToken(
                            signUpAndGetAccessToken("existing-account", "기존 회원"),
                        ),
                    ),
                    ErrorCode.INVALID_ID_TOKEN,
                )
            }

            test("닉네임 오류 후 같은 소셜 인증 정보로 수정해 다시 제출할 수 있다") {
                val loginRequest = socialRequest("retry-account")

                assertError(
                    signUp(
                        signUpRequestFixture(
                            loginRequest,
                            "가".repeat(16),
                        ),
                    ),
                    ErrorCode.NICKNAME_LENGTH,
                )
                signUp(
                    signUpRequestFixture(loginRequest, "다시 시도"),
                ).status shouldBe 201
            }

            test("같은 소셜 계정으로 두 회원을 만들 수 없다") {
                signUpAndGetAccessToken("duplicate-account", "첫 회원")

                assertError(
                    signUp(
                        request("duplicate-account", "다른 회원"),
                    ),
                    ErrorCode.ALREADY_SIGNED_UP,
                )
                userRepository.count() shouldBe 1L
            }

            test("같은 계정의 동시 가입은 한 회원만 만든다") {
                val first = request("concurrent-account", "첫 닉네임")
                val second = request("concurrent-account", "둘째 닉네임")

                parallelStatuses(
                    { signUp(first) },
                    { signUp(second) },
                ).shouldContainExactlyInAnyOrder(201, 409)
                userRepository.count() shouldBe 1L
            }

            test("서로 다른 계정이 같은 닉네임으로 동시에 가입하면 한 명만 저장한다") {
                val first = request("first-account", "같은 이름")
                val second = request("second-account", "같은 이름")

                parallelStatuses(
                    { signUp(first) },
                    { signUp(second) },
                ).shouldContainExactlyInAnyOrder(201, 409)
                userRepository.count() shouldBe 1L
            }

            test("특수문자는 허용하고 저장한다") {
                signUpAndGetAccessToken("special-account", "가은_!@#*+")
                userRepository.findAll().single().nickname shouldBe "가은_!@#*+"
            }

            test("앞뒤 공백은 제거하고 중간 연속 공백은 하나로 바꾼다") {
                signUpAndGetAccessToken("space-account", "   가     은   ")
                userRepository.findAll().single().nickname shouldBe "가 은"
            }

            test("공백 정리 이후의 값으로 15자 제한을 검사한다") {
                signUpAndGetAccessToken(
                    "length-account",
                    "  " + "가".repeat(15) + "  ",
                )
                userRepository.findAll().single().nickname shouldBe "가".repeat(15)
            }

            test("분해된 한글은 NFC로 합친 뒤 15자를 검사한다") {
                signUpAndGetAccessToken(
                    "decomposed-account",
                    "\u1100\u1161\u11A8".repeat(15),
                )
                userRepository.findAll().single().nickname shouldBe "각".repeat(15)
            }

            test("원문 100자는 정리 후 저장하고 101자는 정리 전에 거절한다") {
                signUpAndGetAccessToken(
                    "raw-limit-account",
                    " ".repeat(99) + "가",
                )
                assertError(
                    signUp(
                        request(
                            "raw-over-limit-account",
                            " ".repeat(100) + "나",
                        ),
                    ),
                    ErrorCode.INVALID_INPUT,
                )
                userRepository.count() shouldBe 1L
            }

            test("정리 후 16자인 닉네임은 길이 오류로 거절한다") {
                assertError(
                    signUp(
                        request(
                            "normalized-over-limit",
                            "가".repeat(16),
                        ),
                    ),
                    ErrorCode.NICKNAME_LENGTH,
                )
            }

            listOf("♥", "©", "™", "☀", "✔", "♡", "☆").forEach { symbol ->
                test("텍스트 기호 $symbol 은 가입과 사용 가능 여부 조회에서 허용한다") {
                    data(availability(symbol)).path("available").asBoolean() shouldBe true
                    signUpAndGetAccessToken("text-symbol-account", symbol)
                    data(availability(symbol)).path("available").asBoolean() shouldBe false
                }
            }

            test("공백만 입력한 닉네임은 미입력으로 거절한다") {
                assertError(
                    signUp(
                        request("blank-account", "   "),
                    ),
                    ErrorCode.INVALID_INPUT,
                )
            }

            listOf("가은😀", "가은1️⃣", "가은1\u20E3", "가은💗", "가은🇰🇷").forEach { nickname ->
                test("이모지 닉네임 $nickname 거절") {
                    assertError(
                        signUp(
                            request("emoji-account", nickname),
                        ),
                        ErrorCode.NICKNAME_EMOJI_NOT_ALLOWED,
                    )
                }
            }

            test("눈에 보이지 않는 제어 문자만으로 가입할 수 없다") {
                assertError(
                    signUp(
                        request("invisible-account", "\u200B"),
                    ),
                    ErrorCode.NICKNAME_INVALID_CHAR,
                )
            }

            listOf(
                0x034F,
                0x115F,
                0x1160,
                0x17B4,
                0x17B5,
                0x180B,
                0x180D,
                0x180E,
                0x180F,
                0x200B,
                0x2800,
                0x3164,
                0xFE00,
                0xFE0F,
                0xFFA0,
                0xE0100,
                0xE01EF,
            ).forEach { codePoint ->
                test("U+${codePoint.toString(16).uppercase()} 단독 입력과 기존 닉네임 뒤에 붙이는 우회를 두 API 모두 거절한다") {
                    signUpAndGetAccessToken("visible-account", "민경")
                    val invisible = String(Character.toChars(codePoint))

                    listOf(
                        invisible,
                        "민경" + invisible,
                    ).forEach { nickname ->
                        assertError(
                            signUp(
                                request("invisible-account", nickname),
                            ),
                            ErrorCode.NICKNAME_INVALID_CHAR,
                        )
                        assertError(
                            availability(nickname),
                            ErrorCode.NICKNAME_INVALID_CHAR,
                        )
                    }
                    userRepository.count() shouldBe 1L
                }
            }

            test("텍스트 기호를 이모지로 바꾸는 선택자도 거절한다") {
                assertError(
                    signUp(
                        request("emoji-selector", "♥\uFE0F"),
                    ),
                    ErrorCode.NICKNAME_INVALID_CHAR,
                )
                assertError(
                    availability("♥\uFE0F"),
                    ErrorCode.NICKNAME_INVALID_CHAR,
                )
            }

            test("정규화한 닉네임이 중복되면 수정 후 다시 제출할 수 있다") {
                signUpAndGetAccessToken("first-account", "ＦＯＯ")
                val loginRequest = socialRequest("second-account")

                assertError(
                    signUp(
                        signUpRequestFixture(loginRequest, "foo"),
                    ),
                    ErrorCode.NICKNAME_TAKEN,
                )
                signUp(
                    signUpRequestFixture(loginRequest, "다른 이름"),
                ).status shouldBe 201
            }
        }

        context("GET /api/v1/nicknames/availability") {
            test("가입과 동일한 공백 처리 후 중복을 확인한다") {
                signUpAndGetAccessToken("known-account", "가 은")
                data(availability("  가     은  ")).path("available").asBoolean() shouldBe false
            }

            test("별도로 요청되지 않은 금칙어 정책은 적용하지 않는다") {
                data(availability("admin")).path("available").asBoolean() shouldBe true
            }

            test("중복 확인에서도 이모지는 거절한다") {
                assertError(
                    availability("가은😀"),
                    ErrorCode.NICKNAME_EMOJI_NOT_ALLOWED,
                )
            }

            test("중복 확인에서도 공백만 입력하면 거절한다") {
                assertError(
                    availability("   "),
                    ErrorCode.INVALID_INPUT,
                )
            }

            test("중복 확인의 과도하게 긴 입력은 거절한다") {
                assertError(
                    availability("가".repeat(1000)),
                    ErrorCode.INVALID_INPUT,
                )
            }

            test("중복 확인도 원문 100자와 정리 후 15자 제한을 구분한다") {
                data(availability(" ".repeat(99) + "가")).path("available").asBoolean() shouldBe true
                assertError(
                    availability(" ".repeat(100) + "가"),
                    ErrorCode.INVALID_INPUT,
                )
                assertError(
                    availability("가".repeat(16)),
                    ErrorCode.NICKNAME_LENGTH,
                )
            }
        }

        test("서비스를 직접 호출해도 과도한 원문은 DB에 보내기 전에 거절한다") {
            shouldThrow<proov.global.exception.CustomException> {
                userService.isNicknameAvailable(" ".repeat(100) + "가")
            }.errorCode shouldBe ErrorCode.INVALID_INPUT
        }

        context("공개 API의 메서드와 context path") {
            test("context path가 있어도 로그인은 오래된 Bearer 헤더를 무시한다") {
                val response = mockMvc.post("/proov/api/v1/auth/login") {
                    contextPath = "/proov"
                    header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt")
                    contentType = MediaType.APPLICATION_JSON
                    content = jsonMapper.writeValueAsString(socialRequest("context-login"))
                }.andReturn().response

                response.status shouldBe 200
            }

            test("context path가 있어도 회원가입은 오래된 Bearer 헤더를 무시한다") {
                val response = mockMvc.post("/proov/api/v1/auth/sign-up") {
                    contextPath = "/proov"
                    header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt")
                    contentType = MediaType.APPLICATION_JSON
                    content = jsonMapper.writeValueAsString(request("context-signup"))
                }.andReturn().response

                response.status shouldBe 201
            }

            test("context path가 있어도 닉네임 조회는 오래된 Bearer 헤더를 무시한다") {
                val response = mockMvc.get("/proov/api/v1/nicknames/availability") {
                    contextPath = "/proov"
                    header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt")
                    param("value", "수달")
                }.andReturn().response

                response.status shouldBe 200
            }

            listOf("/api/v1/auth/login", "/api/v1/auth/sign-up", "/api/v1/auth/signup").forEach { path ->
                test("GET $path 는 POST 공개 설정을 공유하지 않는다") {
                    assertError(
                        mockMvc.get(path).andReturn().response,
                        ErrorCode.UNAUTHORIZED,
                    )
                }
            }

            test("POST 닉네임 조회는 GET 공개 설정을 공유하지 않는다") {
                assertError(
                    mockMvc.post("/api/v1/nicknames/availability").andReturn().response,
                    ErrorCode.UNAUTHORIZED,
                )
            }

            test("context path가 있는 프로필 조회도 인증 없이 접근할 수 없다") {
                assertError(
                    mockMvc.get("/proov/api/v1/users/me") { contextPath = "/proov" }.andReturn().response,
                    ErrorCode.UNAUTHORIZED,
                )
            }
        }

        test("내 프로필 조회는 Access Token 없이 호출할 수 없다") {
            assertError(
                mockMvc.get("/api/v1/users/me").andReturn().response,
                ErrorCode.UNAUTHORIZED,
            )
        }

        context("인증 저장소 장애 응답") {
            val socialId = "storage-test-account"
            val submittedToken = "storage-refresh-token"

            // 저장소 spy는 평소 실제 JPA 프록시에 위임한다. 장애 응답을 검사하는 동안에만 메서드 하나를 바꾼다.
            beforeEach { reset(userRepository, refreshTokenRepository, loginAttemptRepository) }
            afterEach { reset(userRepository, refreshTokenRepository, loginAttemptRepository) }

            fun protectedRequest(): MockHttpServletResponse {
                val token = accessTokenGenerator.generate(
                    "storage-member",
                    "storage-session",
                    clock.instant().plusSeconds(300),
                )
                return me(token.value)
            }

            test("보호 API의 세션 저장소에 연결할 수 없으면 공통 503으로 응답한다") {
                doThrow(DataAccessResourceFailureException("DB unavailable"))
                    .`when`(refreshTokenRepository).isSessionActive("storage-session", "storage-member", clock.instant())

                assertDefaultError(protectedRequest(), ErrorCode.SERVICE_UNAVAILABLE)
            }

            test("보호 API의 세션 조회 쿼리가 잘못되면 공통 500으로 응답한다") {
                doThrow(InvalidDataAccessResourceUsageException("Session lookup failed", SQLException("Session column unavailable", "42703")))
                    .`when`(refreshTokenRepository).isSessionActive("storage-session", "storage-member", clock.instant())

                assertDefaultError(protectedRequest(), ErrorCode.INTERNAL_SERVER_ERROR)
            }

            test("보호 API에서 정상 조회된 세션이 비활성이면 401로 응답한다") {
                assertDefaultError(protectedRequest(), ErrorCode.INVALID_TOKEN)
            }

            test("로그인 시작 중 로그인 시도 저장소에 연결할 수 없으면 공통 503으로 응답한다") {
                doThrow(DataAccessResourceFailureException("DB unavailable"))
                    .`when`(loginAttemptRepository).save(ArgumentMatchers.any(LoginAttempt::class.java))

                val response = postJson("/api/v1/auth/login/start", mapOf("provider" to "KAKAO"))

                assertDefaultError(response, ErrorCode.SERVICE_UNAVAILABLE)
            }

            test("로그인 중 가입 여부를 조회할 회원 저장소에 연결할 수 없으면 공통 503으로 응답하고 로그인 시도는 남긴다") {
                val request = socialRequest(socialId)
                doThrow(DataAccessResourceFailureException("DB unavailable"))
                    .`when`(userRepository).findBySocialProviderAndSocialId(SocialProvider.KAKAO, socialId)

                assertDefaultError(login(request), ErrorCode.SERVICE_UNAVAILABLE)
                loginAttemptRepository.findAll().single().usedAt shouldBe null
            }

            test("로그인 중 회원 행을 잠글 저장소에 연결할 수 없으면 공통 503으로 응답하고 사용한 로그인 시도는 되살리지 않는다") {
                signUpAndGetAccessToken(socialId, "수달")
                val request = socialRequest(socialId)
                doThrow(DataAccessResourceFailureException("DB unavailable"))
                    .`when`(userRepository).findBySocialAccountForUpdate(SocialProvider.KAKAO, socialId)

                assertDefaultError(login(request), ErrorCode.SERVICE_UNAVAILABLE)

                reset(userRepository)
                assertDefaultError(login(request), ErrorCode.LOGIN_ATTEMPT_INVALID)
            }

            test("가입 여부를 확인한 뒤 회원이 사라지면 사용한 로그인 시도 대신 새 로그인을 요구한다") {
                // 첫 조회에만 회원이 있는 것으로 답한다. 뒤이어 회원 행을 잠그는 실제 조회에서는 회원이 없다.
                doReturn(userFixture()).`when`(userRepository).findBySocialProviderAndSocialId(SocialProvider.KAKAO, socialId)
                val request = socialRequest(socialId)

                assertDefaultError(login(request), ErrorCode.LOGIN_ATTEMPT_INVALID)

                reset(userRepository)
                assertDefaultError(signUp(signUpRequestFixture(request)), ErrorCode.LOGIN_ATTEMPT_INVALID)
            }

            test("가입 중 회원 저장소에 연결할 수 없으면 공통 503으로 응답한다") {
                doThrow(DataAccessResourceFailureException("DB unavailable"))
                    .`when`(userRepository).findBySocialProviderAndSocialId(SocialProvider.KAKAO, socialId)

                assertDefaultError(signUp(request(socialId)), ErrorCode.SERVICE_UNAVAILABLE)
            }

            test("닉네임 조회 중 회원 저장소에 연결할 수 없으면 공통 503으로 응답한다") {
                doThrow(DataAccessResourceFailureException("DB unavailable")).`when`(userRepository).existsByNicknameKey("수달")

                assertDefaultError(availability("수달"), ErrorCode.SERVICE_UNAVAILABLE)
            }

            test("재발급 트랜잭션에서 DB 연결을 얻을 수 없으면 공통 503으로 응답한다") {
                doThrow(CannotCreateTransactionException("Cannot begin transaction", SQLTransientConnectionException()))
                    .`when`(refreshTokenRepository).findUserIdByTokenHash(RandomTokenGenerator.hash(submittedToken))

                assertDefaultError(refresh(submittedToken), ErrorCode.SERVICE_UNAVAILABLE)
            }

            test("로그아웃 트랜잭션의 연결 장애는 공통 503이고 같은 토큰으로 재시도할 수 있다") {
                val session = signUpAndGetTokens(socialId)
                doThrow(TransactionSystemException("Commit failed", SQLException("Connection lost", "08006")))
                    .`when`(refreshTokenRepository).findUserIdByTokenHash(RandomTokenGenerator.hash(session.refreshToken))

                assertDefaultError(logout(session.refreshToken), ErrorCode.SERVICE_UNAVAILABLE)

                reset(refreshTokenRepository)
                me(session.accessToken).status shouldBe 200
                logout(session.refreshToken).status shouldBe 200
                assertDefaultError(me(session.accessToken), ErrorCode.INVALID_TOKEN)
            }

            test("로그아웃 트랜잭션에서 연결 장애가 아닌 오류는 500으로 응답한다") {
                doThrow(TransactionSystemException("Commit failed", SQLException("Constraint violation", "23505")))
                    .`when`(refreshTokenRepository).findUserIdByTokenHash(RandomTokenGenerator.hash(submittedToken))

                assertDefaultError(logout(submittedToken), ErrorCode.INTERNAL_SERVER_ERROR)
            }

            test("연결 장애와 무관한 트랜잭션 실패는 500으로 응답한다") {
                doThrow(CannotCreateTransactionException("Transaction configuration error", IllegalStateException()))
                    .`when`(refreshTokenRepository).findUserIdByTokenHash(RandomTokenGenerator.hash(submittedToken))

                assertDefaultError(refresh(submittedToken), ErrorCode.INTERNAL_SERVER_ERROR)
            }
        }

        context("POST /api/v1/auth/refresh") {
            test("Refresh Token을 교체하고 원문 대신 해시만 저장한다") {
                val initialTokens = signUpAndGetTokens("refresh-account")

                val refreshResponse = refresh(initialTokens.refreshToken)
                val rotatedTokens = tokenResponse(refreshResponse)

                refreshResponse.status shouldBe 200
                (rotatedTokens.refreshToken != initialTokens.refreshToken) shouldBe true
                val storedHashes = refreshTokenRepository.findAll().map { it.tokenHash }
                storedHashes.shouldContain(RandomTokenGenerator.hash(initialTokens.refreshToken))
                storedHashes.shouldContain(RandomTokenGenerator.hash(rotatedTokens.refreshToken))
                storedHashes.shouldNotContain(initialTokens.refreshToken)
                storedHashes.shouldNotContain(rotatedTokens.refreshToken)
                me(rotatedTokens.accessToken).status shouldBe 200
            }

            test("동시 재발급에서는 새 토큰을 한 번만 발급한다") {
                val initialTokens = signUpAndGetTokens("refresh-race")

                val statuses = parallelSessionStatuses(
                    { refresh(initialTokens.refreshToken) },
                    { refresh(initialTokens.refreshToken) },
                )

                statuses.shouldContainExactlyInAnyOrder(200, 409)
            }

            test("회전 직후 중복 요청은 409이고 세션은 유지한다") {
                val initialTokens = signUpAndGetTokens("refresh-retry")
                val rotatedTokens = tokenResponse(refresh(initialTokens.refreshToken))

                val duplicateResponse = refresh(initialTokens.refreshToken)

                assertError(duplicateResponse, ErrorCode.REFRESH_TOKEN_RACE)
                me(rotatedTokens.accessToken).status shouldBe 200
            }

            test("요청 도착 후 잠금 대기 중 유예 시간이 지나도 정상 중복으로 처리한다") {
                val initialTokens = signUpAndGetTokens("refresh-queued")
                val rotatedTokens = tokenResponse(refresh(initialTokens.refreshToken))
                val duplicateRequestReceivedAt = clock.instant()
                clock.advance(Duration.ofSeconds(11))

                refreshTokenService.refresh(
                    initialTokens.refreshToken,
                    duplicateRequestReceivedAt,
                ) shouldBe TokenRefreshResult.DuplicateRequest
                me(rotatedTokens.accessToken).status shouldBe 200
            }

            test("로그인 30일 후 세션이 만료되며 마지막 회전도 기한을 연장하지 않는다") {
                val sessionStartedAt = clock.instant()
                val initialTokens = signUpAndGetTokens("absolute-expiry")
                val sessionExpiresAt = sessionStartedAt.plus(Duration.ofDays(30)).truncatedTo(ChronoUnit.MICROS)
                initialTokens.refreshTokenExpiresAt shouldBe sessionExpiresAt
                clock.advance(
                    Duration.between(
                        clock.instant(),
                        sessionExpiresAt.minusSeconds(60),
                    ),
                )

                val rotatedTokens = tokenResponse(refresh(initialTokens.refreshToken))
                rotatedTokens.refreshTokenExpiresAt shouldBe sessionExpiresAt
                rotatedTokens.accessTokenExpiresAt shouldBe sessionExpiresAt.truncatedTo(ChronoUnit.SECONDS)
                SignedJWT.parse(rotatedTokens.accessToken).jwtClaimsSet.expirationTime.toInstant() shouldBe rotatedTokens.accessTokenExpiresAt
                val refreshRequestReceivedAt = clock.instant()
                clock.advance(Duration.ofMinutes(1))

                refreshTokenService.refresh(
                    rotatedTokens.refreshToken,
                    refreshRequestReceivedAt,
                ) shouldBe TokenRefreshResult.InvalidToken
                assertError(
                    refresh(rotatedTokens.refreshToken),
                    ErrorCode.REFRESH_TOKEN_INVALID,
                )
            }

            test("세션 만료까지 30초 남으면 기존 토큰을 소비하지 않고 재발급을 거절한다") {
                val initialTokens = signUpAndGetTokens("refresh-near-expiry")
                clock.advance(
                    Duration.between(
                        clock.instant(),
                        initialTokens.refreshTokenExpiresAt.minusSeconds(30),
                    ),
                )

                assertError(
                    refresh(initialTokens.refreshToken),
                    ErrorCode.REFRESH_TOKEN_INVALID,
                )

                val storedRefreshToken = refreshTokenRepository.findAll().single()
                storedRefreshToken.tokenHash shouldBe RandomTokenGenerator.hash(initialTokens.refreshToken)
                storedRefreshToken.usedAt shouldBe null
                storedRefreshToken.revokedAt shouldBe null
            }

            test("유예 이후 이전 토큰을 재사용하면 오류 응답 전에 세션 폐기를 커밋한다") {
                val initialTokens = signUpAndGetTokens("refresh-reuseResponse")
                val rotatedTokens = tokenResponse(refresh(initialTokens.refreshToken))
                clock.advance(Duration.ofSeconds(11))

                val reuseResponse = refresh(initialTokens.refreshToken)

                assertError(reuseResponse, ErrorCode.REFRESH_TOKEN_REUSED)
                refresh(rotatedTokens.refreshToken).status shouldBe 401
                me(rotatedTokens.accessToken).status shouldBe 401
            }

            test("등록되지 않은 토큰이면 401로 거절한다") {
                assertError(
                    refresh("unknown-token"),
                    ErrorCode.REFRESH_TOKEN_INVALID,
                )
            }

            test("만료된 토큰이면 401로 거절한다") {
                val initialTokens = signUpAndGetTokens("refresh-expired")
                clock.advance(Duration.ofDays(31))

                assertError(
                    refresh(initialTokens.refreshToken),
                    ErrorCode.REFRESH_TOKEN_INVALID,
                )
            }
        }

        context("POST /api/v1/auth/logout") {
            test("현재 세션만 폐기하고 다른 기기의 세션은 유지한다") {
                val targetSessionTokens = signUpAndGetTokens("logout-account")
                val otherSessionTokens = tokenResponse(
                    loginSocialAccount("logout-account"),
                    signedIn = true,
                )

                val logoutResponse = logout(
                    refreshToken = targetSessionTokens.refreshToken,
                    accessToken = otherSessionTokens.accessToken,
                )

                logoutResponse.status shouldBe 200
                body(logoutResponse).path("data").isNull shouldBe true
                me(targetSessionTokens.accessToken).status shouldBe 401
                refresh(targetSessionTokens.refreshToken).status shouldBe 401
                me(otherSessionTokens.accessToken).status shouldBe 200
                refresh(otherSessionTokens.refreshToken).status shouldBe 200
            }
        }

        context("로그아웃 재시도") {
            test("JPQL 일괄 폐기는 회전 이력까지 포함하고 다른 로그인 토큰은 보존한다") {
                val initialTokens = signUpAndGetTokens("bulk-logout")
                val rotatedTokens = tokenResponse(refresh(initialTokens.refreshToken))
                val otherSessionTokens = tokenResponse(
                    loginSocialAccount("bulk-logout"),
                    signedIn = true,
                )
                val targetTokenHashes = setOf(
                    RandomTokenGenerator.hash(initialTokens.refreshToken),
                    RandomTokenGenerator.hash(rotatedTokens.refreshToken),
                )

                logout(initialTokens.refreshToken).status shouldBe 200

                val storedTokens = refreshTokenRepository.findAll()
                val revokedTokens = storedTokens.filter { it.tokenHash in targetTokenHashes }
                revokedTokens.size shouldBe 2
                revokedTokens.all { it.revokedAt != null } shouldBe true
                storedTokens.single { it.tokenHash == RandomTokenGenerator.hash(otherSessionTokens.refreshToken) }.revokedAt shouldBe null
            }

            test("로그아웃을 재시도해도 최초 폐기 시각을 덮어쓰지 않는다") {
                val initialTokens = signUpAndGetTokens("repeat-logout-time")
                logout(initialTokens.refreshToken).status shouldBe 200
                val firstRevokedAt = refreshTokenRepository.findAll().single().revokedAt
                clock.advance(Duration.ofMinutes(1))

                logout(initialTokens.refreshToken).status shouldBe 200

                refreshTokenRepository.findAll().single().revokedAt shouldBe firstRevokedAt
            }

            test("재발급 응답이 유실되면 이전 Refresh Token으로 새 토큰까지 폐기한다") {
                val initialTokens = signUpAndGetTokens("lost-rotation")
                val rotatedTokens = tokenResponse(refresh(initialTokens.refreshToken))

                logout(initialTokens.refreshToken).status shouldBe 200
                logout(initialTokens.refreshToken).status shouldBe 200
                me(rotatedTokens.accessToken).status shouldBe 401
                assertError(
                    refresh(rotatedTokens.refreshToken),
                    ErrorCode.REFRESH_TOKEN_INVALID,
                )
            }

            test("만료된 Access Token 헤더와 함께 로그아웃한 뒤 같은 요청을 재시도할 수 있다") {
                clock.advance(Duration.ofHours(-2))
                val initialTokens = signUpAndGetTokens("expired-bearer")
                clock.reset()
                assertError(
                    me(initialTokens.accessToken),
                    ErrorCode.EXPIRED_TOKEN,
                )

                logout(initialTokens.refreshToken, initialTokens.accessToken).status shouldBe 200
                logout(initialTokens.refreshToken, initialTokens.accessToken).status shouldBe 200
                assertError(
                    refresh(initialTokens.refreshToken),
                    ErrorCode.REFRESH_TOKEN_INVALID,
                )
            }

            test("알 수 없는 토큰의 로그아웃은 성공하고 빈 토큰은 거절한다") {
                logout("unregistered-token").status shouldBe 200
                assertError(
                    logout(" "),
                    ErrorCode.INVALID_INPUT,
                )
            }

            test("동시에 실행한 재발급과 로그아웃이 끝나면 활성 세션이 남지 않는다") {
                val initialTokens = signUpAndGetTokens("logout-race")
                val (refreshStatus, logoutStatus) = parallelSessionStatuses(
                    { refresh(initialTokens.refreshToken) },
                    { logout(initialTokens.refreshToken) },
                )

                logoutStatus shouldBe 200
                (
                    refreshStatus in setOf(200, 401)
                    ) shouldBe true
                refreshTokenRepository.findAll().all { it.revokedAt != null } shouldBe true
                me(initialTokens.accessToken).status shouldBe 401
            }
        }

        context("POST /api/v1/auth/withdrawal") {
            test("Access Token 없이 탈퇴할 수 없다") {
                val response = postJson("/api/v1/auth/withdrawal", mapOf("reason" to "NOT_USING", "confirmed" to true))

                assertError(response, ErrorCode.UNAUTHORIZED)
            }

            test("회원 행은 남기고 소셜 계정 ID와 닉네임 정보를 지우며 탈퇴 이유를 저장한다") {
                val session = signUpAndGetTokens("withdraw-account", "떠나는 수달", SocialProvider.GOOGLE)
                val userId = userRepository.findAll().single().id

                val response = withdraw(session.accessToken)

                val withdrawnUser = jdbcTemplate.queryForMap("select * from users where id = ?", userId)
                val withdrawal = jdbcTemplate.queryForMap("select * from user_withdrawals where user_id = ?", userId)
                assertSoftly {
                    response.status shouldBe 200

                    // Google은 서버가 해제할 연결이 없어 안내 주소 없이 상태만 반환한다.
                    data(response).properties().map { it.key } shouldBe listOf("revocationStatus")
                    data(response).path("revocationStatus").asString() shouldBe "NOT_REQUIRED"
                    (withdrawnUser["deleted_at"] != null) shouldBe true
                    withdrawnUser["social_id"] shouldBe null
                    withdrawnUser["nickname_key"] shouldBe null
                    withdrawnUser["time_zone"] shouldBe null
                    withdrawnUser["nickname"] shouldBe "탈퇴한 사용자"
                    withdrawal["reason"] shouldBe "NOT_USING"
                    withdrawal["detail"] shouldBe null
                    userRepository.count() shouldBe 0L
                    socialUnlinkTaskRepository.count() shouldBe 0L
                }
            }

            test("모든 기기의 세션을 폐기해 탈퇴 전에 받은 Access Token과 Refresh Token을 거절한다") {
                val firstSession = signUpAndGetTokens("withdraw-sessions", provider = SocialProvider.GOOGLE)
                val secondSession = tokenResponse(loginSocialAccount("withdraw-sessions", SocialProvider.GOOGLE), signedIn = true)

                withdraw(firstSession.accessToken).status shouldBe 200

                assertError(me(firstSession.accessToken), ErrorCode.INVALID_TOKEN)
                assertError(me(secondSession.accessToken), ErrorCode.INVALID_TOKEN)
                assertError(refresh(firstSession.refreshToken), ErrorCode.REFRESH_TOKEN_INVALID)
                assertError(refresh(secondSession.refreshToken), ErrorCode.REFRESH_TOKEN_INVALID)

                // 같은 토큰으로 다시 탈퇴를 요청해도 인증 단계에서 거절되고 탈퇴 이유는 한 번만 남는다.
                assertError(withdraw(firstSession.accessToken), ErrorCode.INVALID_TOKEN)
                jdbcTemplate.queryForObject("select count(*) from user_withdrawals", Long::class.java) shouldBe 1L
            }

            test("탈퇴한 소셜 계정과 닉네임으로 다시 가입하면 새 회원 ID를 받는다") {
                val session = signUpAndGetTokens("rejoin-account", "돌아온 수달", SocialProvider.GOOGLE)
                val withdrawnUserId = data(me(session.accessToken)).path("id").asString()
                withdraw(session.accessToken).status shouldBe 200

                val rejoinedTokens = signUpAndGetTokens("rejoin-account", "돌아온 수달", SocialProvider.GOOGLE)

                val rejoinedUserId = data(me(rejoinedTokens.accessToken)).path("id").asString()
                (rejoinedUserId != withdrawnUserId) shouldBe true
                userRepository.count() shouldBe 1L
                jdbcTemplate.queryForObject("select count(*) from users", Long::class.java) shouldBe 2L
                assertError(me(session.accessToken), ErrorCode.INVALID_TOKEN)
            }

            test("탈퇴 안내를 확인하지 않으면 400이며 회원과 세션을 유지한다") {
                val session = signUpAndGetTokens("unconfirmed")

                assertError(withdraw(session.accessToken, confirmed = false), ErrorCode.WITHDRAWAL_CONFIRMATION_REQUIRED)
                assertError(withdraw(session.accessToken, confirmed = null), ErrorCode.INVALID_INPUT)

                me(session.accessToken).status shouldBe 200
                userRepository.count() shouldBe 1L
            }

            test("탈퇴 이유는 정해진 값만 받고 기타가 아닌 이유에 상세 내용을 붙이면 거절한다") {
                val session = signUpAndGetTokens("withdraw-reason")

                assertError(withdraw(session.accessToken, reason = "BORED"), ErrorCode.INVALID_INPUT)
                assertError(withdraw(session.accessToken, reason = null), ErrorCode.INVALID_INPUT)
                assertError(withdraw(session.accessToken, detail = "기타가 아닌데 적은 상세 내용입니다"), ErrorCode.INVALID_INPUT)

                me(session.accessToken).status shouldBe 200
            }

            test("기타 이유의 상세 내용은 앞뒤 공백을 뺀 15~300자이며 이모지도 한 글자로 센다") {
                val session = signUpAndGetTokens("withdraw-detail", provider = SocialProvider.GOOGLE)
                val invalidDetails = listOf(null, "   ", "가".repeat(14), "  " + "가".repeat(14) + "  ", "가".repeat(301))

                invalidDetails.forEach { detail ->
                    assertError(withdraw(session.accessToken, "OTHER", detail), ErrorCode.WITHDRAWAL_DETAIL_INVALID)
                }
                me(session.accessToken).status shouldBe 200

                // UTF-16으로는 600자인 이모지 300개도 300자로 세어 받는다.
                withdraw(session.accessToken, "OTHER", "😀".repeat(300)).status shouldBe 200
                val storedDetail = jdbcTemplate.queryForObject("select detail from user_withdrawals", String::class.java)
                storedDetail shouldBe "😀".repeat(300)
            }

            test("Kakao는 Admin Key와 회원번호로 연결을 해제하고 완료되면 바로 다시 가입할 수 있다") {
                val session = signUpAndGetTokens("1234567890")
                val unlinkRequest = slot<HttpEntity<MultiValueMap<String, String>>>()
                every { restOperations.postForObject(KakaoOAuthClient.UNLINK_ENDPOINT, capture(unlinkRequest), JsonNode::class.java) } answers {
                    // 탈퇴를 커밋한 뒤 트랜잭션 밖에서 호출해야 제공자 장애가 탈퇴를 되돌리지 않는다.
                    TransactionSynchronizationManager.isActualTransactionActive() shouldBe false
                    userRepository.count() shouldBe 0L
                    jsonMapper.readTree("""{"id":1234567890}""")
                }

                val response = withdraw(session.accessToken)

                data(response).path("revocationStatus").asString() shouldBe "COMPLETED"
                data(response).has("revocationUrl") shouldBe false
                unlinkRequest.captured.headers.getFirst(HttpHeaders.AUTHORIZATION)?.startsWith("KakaoAK ") shouldBe true
                unlinkRequest.captured.body?.getFirst("target_id_type") shouldBe "user_id"
                unlinkRequest.captured.body?.getFirst("target_id") shouldBe "1234567890"
                socialUnlinkTaskRepository.count() shouldBe 0L
                signUpAndGetTokens("1234567890").accessToken.shouldNotBeBlank()
            }

            test("Kakao 연결 해제가 실패해도 탈퇴는 유지하고 해제가 끝날 때까지 로그인과 재가입을 막는다") {
                val session = signUpAndGetTokens("kakao-pending")
                stubKakaoUnlinkFailure()

                val response = withdraw(session.accessToken)

                response.status shouldBe 200
                data(response).path("revocationStatus").asString() shouldBe "PENDING"
                userRepository.count() shouldBe 0L
                assertError(me(session.accessToken), ErrorCode.INVALID_TOKEN)
                val unlinkTask = socialUnlinkTaskRepository.findAll().single()
                unlinkTask.status shouldBe UnlinkTaskStatus.PENDING
                unlinkTask.attempts shouldBe 1
                unlinkTask.lastFailureType shouldBe ResourceAccessException::class.java.name
                assertError(loginSocialAccount("kakao-pending"), ErrorCode.WITHDRAWAL_PENDING)
                assertError(signUp(request("kakao-pending")), ErrorCode.WITHDRAWAL_PENDING)
                userRepository.count() shouldBe 0L
            }

            test("이미 연결이 끊긴 Kakao 계정의 -101 응답은 해제 완료로 처리한다") {
                val session = signUpAndGetTokens("kakao-unlinked")

                // PostgreSQL이 저장하지 않는 나노초가 붙은 시각에 탈퇴해도 작업을 바로 시작한다.
                clock.reset(Instant.parse("2026-01-01T00:00:00.123456700Z"))
                every { restOperations.postForObject(KakaoOAuthClient.UNLINK_ENDPOINT, any(), JsonNode::class.java) } throws
                    HttpClientErrorException.create(
                        HttpStatus.BAD_REQUEST,
                        "",
                        HttpHeaders(),
                        """{"code":-101}""".toByteArray(),
                        StandardCharsets.UTF_8,
                    )

                val response = withdraw(session.accessToken)

                data(response).path("revocationStatus").asString() shouldBe "COMPLETED"
                socialUnlinkTaskRepository.count() shouldBe 0L
            }

            test("Kakao가 Admin Key를 거절한 응답은 해제 완료로 처리하지 않고 재시도 대상으로 남긴다") {
                val session = signUpAndGetTokens("kakao-unauthorized")
                every { restOperations.postForObject(KakaoOAuthClient.UNLINK_ENDPOINT, any(), JsonNode::class.java) } throws
                    HttpClientErrorException.create(
                        HttpStatus.UNAUTHORIZED,
                        "",
                        HttpHeaders(),
                        """{"code":-401}""".toByteArray(),
                        StandardCharsets.UTF_8,
                    )

                data(withdraw(session.accessToken)).path("revocationStatus").asString() shouldBe "PENDING"
                socialUnlinkTaskRepository.count() shouldBe 1L
            }
        }

        context("소셜 연결 해제 설정") {
            test("Client ID를 설정한 제공자는 연결 해제 키가 없으면 설정 검증에서 거절하고 비워 둔 제공자는 키 없이 통과한다") {
                val enabledWithoutKeys = OAuthProperties(
                    apple = OAuthProperties.Apple(clientIds = listOf("apple-client")),
                    kakao = OAuthProperties.Kakao(clientIds = listOf("kakao-client")),
                )
                val enabledWithInvalidEncryptionKey = OAuthProperties(
                    apple = OAuthProperties.Apple(listOf("apple-client"), "team", "key", "AuthKey.p8"),
                    tokenEncryptionKey = "not-32-bytes",
                )

                // Apple 서명 키, Kakao Admin Key, 토큰 암호화 키가 각각 한 건씩 거절된다.
                validator.validate(enabledWithoutKeys).size shouldBe 3
                validator.validate(enabledWithInvalidEncryptionKey).size shouldBe 1
                validator.validate(OAuthProperties()).size shouldBe 0
            }
        }

        context("소셜 연결 해제 재시도") {
            test("스케줄러는 시도 시각이 된 작업만 다시 시도하고 성공하면 작업을 지워 재가입을 허용한다") {
                val session = signUpAndGetTokens("kakao-retry")
                stubKakaoUnlinkFailure()
                withdraw(session.accessToken).status shouldBe 200
                every { restOperations.postForObject(KakaoOAuthClient.UNLINK_ENDPOINT, any(), JsonNode::class.java) } returns
                    jsonMapper.readTree("""{"id":"kakao-retry"}""")

                // 첫 실패 뒤 1분은 기다린다. 그 전의 실행은 작업을 건드리지 않는다.
                clock.advance(Duration.ofSeconds(59))
                socialUnlinkScheduler.retryPendingUnlinks()
                socialUnlinkTaskRepository.count() shouldBe 1L

                clock.advance(Duration.ofSeconds(1))
                socialUnlinkScheduler.retryPendingUnlinks()

                socialUnlinkTaskRepository.count() shouldBe 0L
                signUpAndGetTokens("kakao-retry").accessToken.shouldNotBeBlank()
            }

            test("다섯 번 실패하면 자동 시도를 멈추고 수동 확인 전까지 로그인과 재가입을 막는다") {
                val session = signUpAndGetTokens("kakao-manual")
                stubKakaoUnlinkFailure()
                withdraw(session.accessToken).status shouldBe 200
                val taskId = socialUnlinkTaskRepository.findAll().single().id

                repeat(SocialUnlinkTask.MAX_ATTEMPTS - 1) {
                    clock.advance(Duration.ofHours(2))
                    socialUnlinkProcessor.process(taskId)
                }

                val unlinkTask = socialUnlinkTaskRepository.findById(taskId).orElseThrow()
                unlinkTask.status shouldBe UnlinkTaskStatus.MANUAL_REQUIRED
                unlinkTask.attempts shouldBe SocialUnlinkTask.MAX_ATTEMPTS
                clock.advance(Duration.ofHours(2))
                socialUnlinkService.findReadyTaskIds().shouldNotContain(taskId)
                socialUnlinkProcessor.processAfterWithdrawal(listOf(taskId)) shouldBe RevocationStatus.MANUAL_REQUIRED
                assertError(loginSocialAccount("kakao-manual"), ErrorCode.WITHDRAWAL_MANUAL_REQUIRED)
                assertError(signUp(request("kakao-manual")), ErrorCode.WITHDRAWAL_MANUAL_REQUIRED)
                verify(exactly = SocialUnlinkTask.MAX_ATTEMPTS) {
                    restOperations.postForObject(KakaoOAuthClient.UNLINK_ENDPOINT, any(), JsonNode::class.java)
                }
            }

            test("외부 호출 중 임대가 만료돼 다른 작업자가 가져간 작업은 완료로 응답하지 않는다") {
                val session = signUpAndGetTokens("lease-transfer")
                every { restOperations.postForObject(KakaoOAuthClient.UNLINK_ENDPOINT, any(), JsonNode::class.java) } answers {
                    // 응답을 기다리는 사이 임대 시간 30초가 지나 다른 작업자가 같은 작업을 가져간 상황이다.
                    clock.advance(Duration.ofSeconds(31))
                    val taskId = socialUnlinkTaskRepository.findAll().single().id
                    requireNotNull(socialUnlinkService.claim(taskId))
                    jsonMapper.readTree("""{"id":"lease-transfer"}""")
                }

                val response = withdraw(session.accessToken)

                response.status shouldBe 200
                data(response).path("revocationStatus").asString() shouldBe "PENDING"
                socialUnlinkTaskRepository.count() shouldBe 1L
            }

            test("임대가 만료된 작업자의 완료 기록은 새로 임대한 작업자의 작업을 지우지 않는다") {
                val session = signUpAndGetTokens("lease-fencing")
                stubKakaoUnlinkFailure()
                withdraw(session.accessToken).status shouldBe 200
                val taskId = socialUnlinkTaskRepository.findAll().single().id
                clock.advance(Duration.ofHours(2))
                val expiredClaim = requireNotNull(socialUnlinkService.claim(taskId))

                // 임대 중에는 다른 작업자가 가져갈 수 없고, 30초가 지나면 가져갈 수 있다.
                socialUnlinkService.claim(taskId) shouldBe null
                clock.advance(Duration.ofSeconds(30))
                val currentClaim = requireNotNull(socialUnlinkService.claim(taskId))

                socialUnlinkService.complete(expiredClaim)
                socialUnlinkTaskRepository.existsById(taskId) shouldBe true

                socialUnlinkService.complete(currentClaim)
                socialUnlinkTaskRepository.existsById(taskId) shouldBe false
                socialUnlinkProcessor.processAfterWithdrawal(listOf(taskId)) shouldBe RevocationStatus.COMPLETED
            }
        }

        context("Apple 로그인과 탈퇴") {
            test("Apple 로그인과 회원가입은 인가 코드가 없으면 400 INVALID_INPUT을 반환한다") {
                val loginRequest = loginRequestWithAttempt(SocialProvider.APPLE, "apple-without-code")
                val requestWithoutCode = loginRequestFixture(
                    loginRequest.idToken,
                    "APPLE",
                    loginRequest.loginToken,
                    authorizationCode = null,
                )

                assertError(login(requestWithoutCode), ErrorCode.INVALID_INPUT)
                assertError(signUp(signUpRequestFixture(requestWithoutCode)), ErrorCode.INVALID_INPUT)
                userRepository.count() shouldBe 0L
            }

            test("인가 코드를 ES256으로 서명한 요청으로 교환해 암호화 보관하고 탈퇴 때 그 토큰의 폐기를 요청한다") {
                val exchangeRequest = slot<HttpEntity<MultiValueMap<String, String>>>()
                val revokeRequest = slot<HttpEntity<MultiValueMap<String, String>>>()
                every { restOperations.postForObject(AppleOAuthClient.TOKEN_ENDPOINT, capture(exchangeRequest), JsonNode::class.java) } answers {
                    TransactionSynchronizationManager.isActualTransactionActive() shouldBe false
                    appleTokenResponse("apple-account")
                }
                every { restOperations.postForEntity(AppleOAuthClient.REVOKE_ENDPOINT, capture(revokeRequest), Void::class.java) } answers {
                    TransactionSynchronizationManager.isActualTransactionActive() shouldBe false
                    ResponseEntity.ok().build()
                }

                val session = signUpAndGetTokens("apple-account", provider = SocialProvider.APPLE)

                val exchangeForm = requireNotNull(exchangeRequest.captured.body)
                val clientSecret = SignedJWT.parse(exchangeForm.getFirst("client_secret"))
                val socialCredential = socialCredentialRepository.findAll().single()
                assertSoftly {
                    exchangeForm.getFirst("grant_type") shouldBe "authorization_code"
                    exchangeForm.getFirst("code") shouldBe "integration-authorization-code"
                    exchangeForm.getFirst("client_id") shouldBe "integration-client"
                    exchangeForm.containsKey("redirect_uri") shouldBe false
                    clientSecret.verify(ECDSAVerifier(TestOAuthCredentials.applePublicKey)) shouldBe true
                    clientSecret.header.algorithm shouldBe JWSAlgorithm.ES256
                    clientSecret.header.keyID shouldBe TestOAuthCredentials.APPLE_KEY_ID
                    clientSecret.jwtClaimsSet.issuer shouldBe TestOAuthCredentials.APPLE_TEAM_ID
                    clientSecret.jwtClaimsSet.subject shouldBe "integration-client"
                    clientSecret.jwtClaimsSet.audience shouldBe listOf("https://appleid.apple.com")
                    socialCredential.encryptedRefreshToken.startsWith("v1.") shouldBe true
                    socialCredential.encryptedRefreshToken.shouldNotContain(APPLE_REFRESH_TOKEN)
                }

                val response = withdraw(session.accessToken)

                val revokeForm = requireNotNull(revokeRequest.captured.body)
                assertSoftly {
                    data(response).path("revocationStatus").asString() shouldBe "COMPLETED"
                    revokeForm.getFirst("token") shouldBe APPLE_REFRESH_TOKEN
                    revokeForm.getFirst("token_type_hint") shouldBe "refresh_token"
                    socialCredentialRepository.count() shouldBe 0L
                    socialUnlinkTaskRepository.count() shouldBe 0L
                }
            }

            test("Apple 회원이 다시 로그인하면 새로 교환한 재발급 토큰으로 바꿔 한 건만 보관한다") {
                every { restOperations.postForObject(AppleOAuthClient.TOKEN_ENDPOINT, any(), JsonNode::class.java) } returns
                    appleTokenResponse("apple-relogin")
                signUpAndGetTokens("apple-relogin", provider = SocialProvider.APPLE)
                val firstEncryptedToken = socialCredentialRepository.findAll().single().encryptedRefreshToken

                loginSocialAccount("apple-relogin", SocialProvider.APPLE).status shouldBe 200

                val socialCredential = socialCredentialRepository.findAll().single()
                (socialCredential.encryptedRefreshToken != firstEncryptedToken) shouldBe true
            }

            test("재발급 토큰을 보관하지 않은 Apple 회원은 직접 해제하는 주소를 안내하고 로그인과 재가입을 막는다") {
                val socialId = "apple-without-credential"
                every { restOperations.postForObject(AppleOAuthClient.TOKEN_ENDPOINT, any(), JsonNode::class.java) } returns
                    appleTokenResponse(socialId)
                val session = signUpAndGetTokens(socialId, provider = SocialProvider.APPLE)
                socialCredentialRepository.deleteAllInBatch()

                val response = withdraw(session.accessToken)

                response.status shouldBe 200
                data(response).path("revocationStatus").asString() shouldBe "MANUAL_REQUIRED"
                data(response).path("revocationUrl").asString() shouldBe "https://support.apple.com/102571"
                val unlinkTask = socialUnlinkTaskRepository.findAll().single()
                unlinkTask.status shouldBe UnlinkTaskStatus.MANUAL_REQUIRED
                socialUnlinkService.findReadyTaskIds().shouldNotContain(unlinkTask.id)
                assertError(loginSocialAccount(socialId, SocialProvider.APPLE), ErrorCode.WITHDRAWAL_MANUAL_REQUIRED)
                val signUpRequest = signUpRequestFixture(loginRequestWithAttempt(SocialProvider.APPLE, socialId))
                assertError(signUp(signUpRequest), ErrorCode.WITHDRAWAL_MANUAL_REQUIRED)
                userRepository.count() shouldBe 0L

                // 거절될 가입에는 한 번만 쓸 수 있는 인가 코드를 교환하지 않는다. 교환은 처음 가입할 때 한 번뿐이다.
                verify(exactly = 1) {
                    restOperations.postForObject(AppleOAuthClient.TOKEN_ENDPOINT, any(), JsonNode::class.java)
                }
            }

            listOf("id_token", "refresh_token").forEach { field ->
                test("Apple 코드 교환 응답에 ${field}이 없거나 문자열이 아니면 503이며 회원을 저장하지 않는다") {
                    val socialId = "apple-incomplete"
                    val validResponse = appleTokenResponse(socialId)
                    val responseWithoutField = validResponse.deepCopy().apply { remove(field) }
                    val responseWithNumber = validResponse.deepCopy().put(field, 42)

                    listOf(responseWithoutField, responseWithNumber).forEach { providerResponse ->
                        every { restOperations.postForObject(AppleOAuthClient.TOKEN_ENDPOINT, any(), JsonNode::class.java) } returns
                            providerResponse
                        val signUpRequest = signUpRequestFixture(loginRequestWithAttempt(SocialProvider.APPLE, socialId))

                        assertError(signUp(signUpRequest), ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
                        userRepository.count() shouldBe 0L
                        socialCredentialRepository.count() shouldBe 0L
                    }
                }
            }

            mapOf(
                """{"error":"invalid_grant"}""" to ErrorCode.INVALID_ID_TOKEN,
                """{"error":"invalid_client","error_description":"invalid_grant"}""" to ErrorCode.SOCIAL_LOGIN_UNAVAILABLE,
            ).forEach { (providerError, errorCode) ->
                test("Apple 코드 교환의 400 응답은 error 필드가 invalid_grant일 때만 401이다: ${errorCode.name}") {
                    every { restOperations.postForObject(AppleOAuthClient.TOKEN_ENDPOINT, any(), JsonNode::class.java) } throws
                        HttpClientErrorException.create(
                            HttpStatus.BAD_REQUEST,
                            "",
                            HttpHeaders(),
                            providerError.toByteArray(),
                            StandardCharsets.UTF_8,
                        )
                    val signUpRequest = signUpRequestFixture(loginRequestWithAttempt(SocialProvider.APPLE, "apple-error"))

                    assertError(signUp(signUpRequest), errorCode)
                    userRepository.count() shouldBe 0L
                    socialCredentialRepository.count() shouldBe 0L
                }
            }

            test("다른 Apple 계정의 인가 코드를 섞어 보내면 401이며 재발급 토큰을 저장하지 않는다") {
                every { restOperations.postForObject(AppleOAuthClient.TOKEN_ENDPOINT, any(), JsonNode::class.java) } returns
                    appleTokenResponse("other-account")
                val signUpRequest = signUpRequestFixture(loginRequestWithAttempt(SocialProvider.APPLE, "apple-account"))

                assertError(signUp(signUpRequest), ErrorCode.INVALID_ID_TOKEN)
                userRepository.count() shouldBe 0L
                socialCredentialRepository.count() shouldBe 0L
            }
        }

        context("만료 토큰 정리") {
            test("만료된 이력만 배치로 지우고 활성 세션은 유지한다") {
                val initialTokens = signUpAndGetTokens("cleanup-account")
                val user = userRepository.findAll().single()
                refreshTokenRepository.saveAndFlush(
                    RefreshToken.create(
                        user.id,
                        TSID.Factory.getTsid().toString(),
                        RandomTokenGenerator.hash("expired-token"),
                        clock.instant().minusSeconds(1),
                    ),
                )

                refreshTokenScheduler.deleteExpiredTokens()

                refreshTokenRepository.findAll().single().tokenHash shouldBe RandomTokenGenerator.hash(initialTokens.refreshToken)
                me(initialTokens.accessToken).status shouldBe 200
            }
        }

        context("POST /api/v1/auth/login/start") {
            test("loginToken과 nonce 원문을 한 번 반환하고 DB에는 해시와 5분 뒤 만료 시각만 남긴다") {
                clock.reset(Instant.parse("2026-01-01T00:00:00.123456789Z"))

                val response = postJson("/api/v1/auth/login/start", mapOf("provider" to "kakao"))

                val loginAttempt = data(response)
                val storedAttempt = loginAttemptRepository.findAll().single()
                assertSoftly {
                    response.status shouldBe 200
                    loginAttempt.properties().map { it.key }.toSet() shouldBe setOf("loginToken", "nonce", "expiresAt")
                    loginAttempt.path("loginToken").asString() shouldHaveLength 43
                    loginAttempt.path("nonce").asString() shouldHaveLength 43
                    (loginAttempt.path("loginToken").asString() != loginAttempt.path("nonce").asString()) shouldBe true
                    storedAttempt.provider shouldBe SocialProvider.KAKAO
                    storedAttempt.loginTokenHash shouldBe RandomTokenGenerator.hash(loginAttempt.path("loginToken").asString())
                    storedAttempt.nonceHash shouldBe RandomTokenGenerator.hash(loginAttempt.path("nonce").asString())
                    storedAttempt.usedAt shouldBe null

                    // 응답과 저장한 만료 시각은 PostgreSQL이 보관하는 마이크로초까지 같다.
                    storedAttempt.expiresAt shouldBe Instant.parse("2026-01-01T00:05:00.123456Z")
                    Instant.parse(loginAttempt.path("expiresAt").asString()) shouldBe storedAttempt.expiresAt
                    userRepository.count() shouldBe 0L
                }
            }

            test("이전 Access Token이 헤더에 남아 있어도 로그인 시도를 발급한다") {
                val response = mockMvc.post("/api/v1/auth/login/start") {
                    header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt")
                    contentType = MediaType.APPLICATION_JSON
                    content = jsonMapper.writeValueAsString(mapOf("provider" to "KAKAO"))
                }.andReturn().response

                response.status shouldBe 200
            }

            val invalidBodies = linkedMapOf<String, Map<String, String?>>(
                "provider 누락" to emptyMap(),
                "provider가 null" to mapOf("provider" to null),
                "provider가 공백" to mapOf("provider" to " "),
                "지원하지 않는 provider" to mapOf("provider" to "NAVER"),
            )
            invalidBodies.forEach { (name, request) ->
                test("${name}이면 400 INVALID_INPUT을 반환하고 로그인 시도를 저장하지 않는다") {
                    assertError(postJson("/api/v1/auth/login/start", request), ErrorCode.INVALID_INPUT)
                    loginAttemptRepository.count() shouldBe 0L
                }
            }

            test("GET 요청은 POST 공개 설정을 공유하지 않는다") {
                assertError(mockMvc.get("/api/v1/auth/login/start").andReturn().response, ErrorCode.UNAUTHORIZED)
            }
        }

        context("로그인 시도와 nonce 검증") {
            test("발급한 적 없는 loginToken은 서명이 맞는 ID 토큰과 함께 보내도 거절한다") {
                userRepository.saveAndFlush(userFixture())

                assertError(login(loginRequestFixture(tokens.idToken())), ErrorCode.LOGIN_ATTEMPT_INVALID)
                assertError(signUp(signUpRequestFixture(tokens.idToken(socialId = "unissued"))), ErrorCode.LOGIN_ATTEMPT_INVALID)
                userRepository.count() shouldBe 1L
            }

            test("다른 제공자로 시작한 로그인 시도는 사용할 수 없다") {
                val loginAttempt = startLogin(SocialProvider.KAKAO)
                val nonce = loginAttempt.path("nonce").asString()
                val googleIdToken = tokens.idToken(SocialProvider.GOOGLE) { claim("nonce", nonce) }

                val response = login(loginRequestFixture(googleIdToken, "GOOGLE", loginAttempt.path("loginToken").asString()))

                assertError(response, ErrorCode.LOGIN_ATTEMPT_INVALID)
                loginAttemptRepository.findAll().single().usedAt shouldBe null
            }

            mapOf<String, Any?>(
                "누락" to null,
                "다른 로그인 시도의 값" to "another-attempt-nonce",
                "문자열이 아닌 값" to 123,
            ).forEach { (name, nonce) ->
                test("ID 토큰의 nonce가 ${name}이면 서명이 맞아도 로그인과 회원가입을 거절하고 로그인 시도는 남긴다") {
                    userRepository.saveAndFlush(userFixture())
                    val loginRequest = loginRequestWithAttempt { claim("nonce", nonce) }
                    val signUpRequest = signUpRequestFixture(loginRequestWithAttempt(socialId = "new-account") { claim("nonce", nonce) })

                    assertError(login(loginRequest), ErrorCode.INVALID_ID_TOKEN)
                    assertError(signUp(signUpRequest), ErrorCode.INVALID_ID_TOKEN)
                    loginAttemptRepository.findAll().map { it.usedAt } shouldBe listOf(null, null)
                    userRepository.count() shouldBe 1L
                }
            }

            test("기존 회원이 로그인하면 로그인 시도를 사용 처리하고 같은 요청의 재전송을 거절한다") {
                userRepository.saveAndFlush(userFixture())
                val request = loginRequestWithAttempt()

                login(request).status shouldBe 200

                (loginAttemptRepository.findAll().single().usedAt != null) shouldBe true
                assertError(login(request), ErrorCode.LOGIN_ATTEMPT_INVALID)
                refreshTokenRepository.count() shouldBe 1L
            }

            test("같은 로그인 시도를 동시에 보내도 한 요청만 로그인한다") {
                userRepository.saveAndFlush(userFixture())
                val request = loginRequestWithAttempt()

                parallelStatuses(
                    { login(request) },
                    { login(request) },
                ).shouldContainExactlyInAnyOrder(200, 401)
                refreshTokenRepository.count() shouldBe 1L
            }

            test("미가입 계정의 로그인 시도는 로그인에서 남겨 두고 회원가입이 성공할 때 사용 처리한다") {
                val loginRequest = loginRequestWithAttempt(socialId = "new-account")

                login(loginRequest).status shouldBe 200
                loginAttemptRepository.findAll().single().usedAt shouldBe null

                signUp(signUpRequestFixture(loginRequest)).status shouldBe 201
                (loginAttemptRepository.findAll().single().usedAt != null) shouldBe true

                // 가입에 쓴 값으로는 다시 가입하거나 로그인할 수 없다.
                assertError(signUp(signUpRequestFixture(loginRequest, "다른 닉네임")), ErrorCode.LOGIN_ATTEMPT_INVALID)
                assertError(login(loginRequest), ErrorCode.LOGIN_ATTEMPT_INVALID)
                userRepository.count() shouldBe 1L
            }

            test("닉네임 오류로 회원가입이 롤백되면 로그인 시도의 사용 처리도 함께 되돌린다") {
                val loginRequest = loginRequestWithAttempt(socialId = "rollback-account")

                assertError(signUp(signUpRequestFixture(loginRequest, "가".repeat(16))), ErrorCode.NICKNAME_LENGTH)

                loginAttemptRepository.findAll().single().usedAt shouldBe null
                userRepository.count() shouldBe 0L
            }

            test("같은 로그인 시도로 동시에 가입해도 한 회원만 만든다") {
                val loginRequest = loginRequestWithAttempt(socialId = "concurrent-attempt")
                val first = signUpRequestFixture(loginRequest, "첫 닉네임")
                val second = signUpRequestFixture(loginRequest, "둘째 닉네임")

                parallelStatuses(
                    { signUp(first) },
                    { signUp(second) },
                ).shouldContainExactlyInAnyOrder(201, 401)
                userRepository.count() shouldBe 1L
            }

            test("만료 시각 직전까지는 로그인하고 만료 시각부터는 거절한다") {
                userRepository.saveAndFlush(userFixture())
                clock.reset(Instant.parse("2026-01-01T00:00:00Z"))
                val expiresAt = Instant.parse("2026-01-01T00:05:00Z")
                val requestBeforeExpiry = loginRequestWithAttempt()
                val requestAtExpiry = loginRequestWithAttempt()

                clock.reset(expiresAt.minus(1, ChronoUnit.MICROS))
                login(requestBeforeExpiry).status shouldBe 200

                clock.reset(expiresAt)
                assertError(login(requestAtExpiry), ErrorCode.LOGIN_ATTEMPT_INVALID)
                loginAttemptRepository.findAll().count { it.usedAt != null } shouldBe 1
            }

            test("공개키 조회를 기다리는 사이 로그인 시도가 만료되면 미가입 계정에도 프로필 입력을 안내하지 않는다") {
                // 처음 보는 kid로 서명해 공개키를 다시 조회하게 하고, 그 사이 유효 시간이 지나게 한다.
                val freshTokens = OidcTokenFixture()
                val loginAttempt = startLogin()
                val nonce = loginAttempt.path("nonce").asString()
                val request = loginRequestFixture(
                    freshTokens.idToken(socialId = "slow-verification") { claim("nonce", nonce) },
                    loginToken = loginAttempt.path("loginToken").asString(),
                )
                every { restOperations.exchange(any<RequestEntity<*>>(), String::class.java) } answers {
                    clock.advance(Duration.ofMinutes(6))
                    ResponseEntity.ok(freshTokens.publicKeys)
                }

                assertError(login(request), ErrorCode.LOGIN_ATTEMPT_INVALID)
                loginAttemptRepository.findAll().single().usedAt shouldBe null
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
            if (authorization != null) {
                header(HttpHeaders.AUTHORIZATION, authorization)
            }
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

    // 팀 기본 오류의 메시지와 응답 필드까지 확인한다.
    private fun assertDefaultError(
        response: MockHttpServletResponse,
        errorCode: ErrorCode,
    ) {
        assertError(response, errorCode)
        val error = body(response)
        error.path("message").asString() shouldBe errorCode.message
        error.properties().map { it.key }.toSet() shouldBe setOf("status", "code", "message")
    }

    private fun socialRequest(
        socialId: String,
    ): LoginRequest {
        return loginRequestWithAttempt(socialId = socialId)
    }

    // 앱과 같은 순서로 로그인 시작 API를 먼저 호출하고, 응답의 nonce를 넣은 ID 토큰을 테스트 키로 서명해 로그인 요청을 만든다.
    // idToken을 직접 넘기면 서명하지 않고 그 값을 그대로 보낸다.
    private fun loginRequestWithAttempt(
        provider: SocialProvider = SocialProvider.KAKAO,
        socialId: String = "social-user",
        providerValue: String = provider.name,
        idToken: String? = null,
        algorithm: JWSAlgorithm = JWSAlgorithm.RS256,
        customize: JWTClaimsSet.Builder.() -> Unit = {},
    ): LoginRequest {
        val loginAttempt = startLogin(provider)
        val nonce = loginAttempt.path("nonce").asString()
        val submittedIdToken = idToken ?: tokens.idToken(provider, socialId, algorithm = algorithm) {
            claim("nonce", nonce)
            customize()
        }

        return loginRequestFixture(submittedIdToken, providerValue, loginAttempt.path("loginToken").asString())
    }

    private fun startLogin(
        provider: SocialProvider = SocialProvider.KAKAO,
    ): JsonNode {
        val response = postJson("/api/v1/auth/login/start", mapOf("provider" to provider.name))
        response.status shouldBe 200

        return data(response)
    }

    private fun postJson(
        path: String,
        request: Any,
    ): MockHttpServletResponse {
        return mockMvc.post(path) {
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(request)
        }.andReturn().response
    }

    private fun request(
        socialId: String,
        nickname: String = "성실한 수달",
    ): SignUpRequest {
        return signUpRequestFixture(
            socialRequest(socialId),
            nickname,
        )
    }

    private fun requestWithToken(
        idToken: String,
    ): SignUpRequest {
        return signUpRequestFixture(loginRequestWithAttempt(idToken = idToken))
    }

    private fun loginForSignUp(
        request: LoginRequest,
    ): MockHttpServletResponse {
        return mockMvc.post("/api/v1/auth/login") {
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(request)
        }.andReturn().response
    }

    private fun signUp(
        request: Any,
        authorization: String? = null,
        path: String = "/api/v1/auth/sign-up",
    ): MockHttpServletResponse {
        return mockMvc.post(path) {
            authorization?.let {
                header(HttpHeaders.AUTHORIZATION, it)
            }
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(request)
        }.andReturn().response
    }

    private fun signUpAndGetAccessToken(
        socialId: String,
        nickname: String,
    ): String {
        val response = signUp(
            request(socialId, nickname),
        )
        response.status shouldBe 201

        return data(response).path("accessToken").asString()
    }

    private fun me(
        accessToken: String,
    ): MockHttpServletResponse {
        return mockMvc.get("/api/v1/users/me") {
            header(
                HttpHeaders.AUTHORIZATION,
                "Bearer " + accessToken,
            )
        }.andReturn().response
    }

    private fun availability(
        nickname: String,
    ): MockHttpServletResponse {
        return mockMvc.get("/api/v1/nicknames/availability") {
            param("value", nickname)
        }.andReturn().response
    }

    private fun data(
        response: MockHttpServletResponse,
    ): JsonNode {
        return jsonMapper.readTree(response.contentAsString).path("data")
    }

    private fun parallelStatuses(
        first: () -> MockHttpServletResponse,
        second: () -> MockHttpServletResponse,
    ): List<Int> {
        val executor = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        try {
            val tasks = listOf(first, second).map { operation ->
                executor.submit(
                    Callable {
                        start.await()
                        operation().status
                    },
                )
            }
            start.countDown()

            return tasks.map { it.get(15, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    private fun loginSocialAccount(
        socialId: String,
        provider: SocialProvider = SocialProvider.KAKAO,
    ): MockHttpServletResponse {
        return mockMvc.post("/api/v1/auth/login") {
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(loginRequestWithAttempt(provider, socialId))
        }.andReturn().response
    }

    private fun signUpAndGetTokens(
        socialId: String,
        nickname: String = "테스트 회원",
        provider: SocialProvider = SocialProvider.KAKAO,
    ): TokenResponse {
        val loginRequest = loginRequestWithAttempt(provider, socialId)
        val login = mockMvc.post("/api/v1/auth/login") {
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(loginRequest)
        }.andReturn().response
        login.status shouldBe 200

        val response = mockMvc.post("/api/v1/auth/sign-up") {
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(
                signUpRequestFixture(loginRequest, nickname),
            )
        }.andReturn().response
        response.status shouldBe 201

        return tokenResponse(response)
    }

    private fun refresh(
        refreshToken: String,
    ): MockHttpServletResponse {
        return mockMvc.post("/api/v1/auth/refresh") {
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(mapOf("refreshToken" to refreshToken))
        }.andReturn().response
    }

    private fun logout(
        refreshToken: String,
        accessToken: String? = null,
    ): MockHttpServletResponse {
        return mockMvc.post("/api/v1/auth/logout") {
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(mapOf("refreshToken" to refreshToken))
            if (accessToken != null) {
                header(
                    HttpHeaders.AUTHORIZATION,
                    "Bearer $accessToken",
                )
            }
        }.andReturn().response
    }

    // 값을 생략하거나 잘못 보낸 요청도 만들 수 있게 모든 필드를 null로 바꿔 보낼 수 있다.
    private fun withdraw(
        accessToken: String,
        reason: String? = "NOT_USING",
        detail: String? = null,
        confirmed: Boolean? = true,
    ): MockHttpServletResponse {
        return mockMvc.post("/api/v1/auth/withdrawal") {
            header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(mapOf("reason" to reason, "detail" to detail, "confirmed" to confirmed))
        }.andReturn().response
    }

    // Apple 토큰 엔드포인트가 인가 코드를 교환해 돌려주는 응답이다. ID 토큰은 앱이 보낸 것과 같은 테스트 키로 서명한다.
    private fun appleTokenResponse(
        socialId: String,
    ): ObjectNode {
        return jsonMapper.createObjectNode()
            .put("id_token", tokens.idToken(SocialProvider.APPLE, socialId))
            .put("refresh_token", APPLE_REFRESH_TOKEN)
    }

    private fun stubKakaoUnlinkFailure() {
        every { restOperations.postForObject(KakaoOAuthClient.UNLINK_ENDPOINT, any(), JsonNode::class.java) } throws
            ResourceAccessException("unavailable")
    }

    private fun tokenResponse(
        response: MockHttpServletResponse,
        signedIn: Boolean = false,
    ): TokenResponse {
        val data = body(response).path("data")

        return jsonMapper.treeToValue(
            if (signedIn) {
                data.path("tokens")
            } else {
                data
            },
            TokenResponse::class.java,
        )
    }

    private fun body(
        response: MockHttpServletResponse,
    ): JsonNode {
        return jsonMapper.readTree(response.contentAsString)
    }

    private fun parallelSessionStatuses(
        vararg actions: () -> MockHttpServletResponse,
    ): List<Int> {
        val executor = Executors.newFixedThreadPool(actions.size)
        val start = CountDownLatch(1)
        try {
            val futures = actions.map { action ->
                executor.submit(
                    Callable {
                        start.await()
                        action().status
                    },
                )
            }
            start.countDown()
            return futures.map { it.get(10, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }
}

private const val APPLE_REFRESH_TOKEN = "apple-provider-refresh"
