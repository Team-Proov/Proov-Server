package proov.domain.auth.controller

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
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
import org.slf4j.LoggerFactory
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
import org.springframework.test.util.AopTestUtils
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
import proov.domain.auth.entity.RefreshToken
import proov.domain.auth.entity.SocialUnlinkTask
import proov.domain.auth.enums.RevocationStatus
import proov.domain.auth.enums.UnlinkTaskStatus
import proov.domain.auth.repository.LoginChallengeRepository
import proov.domain.auth.repository.RefreshTokenRepository
import proov.domain.auth.repository.SocialCredentialRepository
import proov.domain.auth.repository.SocialUnlinkTaskRepository
import proov.domain.auth.scheduler.RefreshTokenScheduler
import proov.domain.auth.service.LoginChallengeService
import proov.domain.auth.service.RefreshTokenService
import proov.domain.auth.service.SocialUnlinkService
import proov.domain.user.enums.SocialProvider
import proov.domain.user.repository.UserRepository
import proov.domain.user.service.UserService
import proov.fixtures.OidcTokenFixture
import proov.fixtures.loginRequestFixture
import proov.fixtures.loginWithChallengeRequestFixture
import proov.fixtures.signUpRequestFixture
import proov.fixtures.userFixture
import proov.global.auth.jwt.components.AccessTokenGenerator
import proov.global.exception.ErrorCode
import proov.global.exception.GlobalExceptionHandler
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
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
    @Autowired private val credentialRepository: SocialCredentialRepository,
    @Autowired private val unlinkTaskRepository: SocialUnlinkTaskRepository,
    @Autowired private val unlinkProcessor: SocialUnlinkProcessor,
    @Autowired private val unlinkService: SocialUnlinkService,
    @Autowired private val refreshTokenScheduler: RefreshTokenScheduler,
    @Autowired private val refreshTokenService: RefreshTokenService,
    @Autowired private val clock: AdjustableClock,
    @Autowired private val loginChallengeRepository: LoginChallengeRepository,
) : IntegrationSpec() {
    @field:MockitoSpyBean
    private lateinit var userRepository: UserRepository

    @field:MockitoSpyBean
    private lateinit var refreshTokenRepository: RefreshTokenRepository

    @field:MockkSpyBean
    private lateinit var loginChallengeService: LoginChallengeService

    private val challengeServiceSpy: LoginChallengeService
        get() = AopTestUtils.getUltimateTargetObject(loginChallengeService)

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
            every {
                restOperations.postForObject(
                    AppleOAuthClient.TOKEN_ENDPOINT,
                    any(),
                    tools.jackson.databind.JsonNode::class.java,
                )
            } returns
                jsonMapper.readTree(
                    jsonMapper.writeValueAsString(
                        mapOf(
                            "id_token" to tokens.idToken(SocialProvider.APPLE),
                            "refresh_token" to "integration-provider-refresh",
                        ),
                    ),
                )
        }

        context("POST /api/v1/auth/login") {
            context("등록된 회원") {
                SocialProvider.entries.forEach { provider ->
                    test("${provider.name} 계정으로 로그인하면 회원 IDX를 담은 Access Token을 반환한다") {
                        // given
                        val user = userRepository.saveAndFlush(userFixture(provider))
                        val request = loginWithChallengeRequestFixture(mockMvc, jsonMapper, tokens, provider)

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
                    val request = loginWithChallengeRequestFixture(
                        mockMvc,
                        jsonMapper,
                        tokens,
                        providerValue = "kakao",
                    )

                    // when
                    val response = login(request)

                    // then
                    response.status shouldBe HttpStatus.OK.value()
                }

                test("이전 Access Token이 헤더에 남아 있어도 새 로그인을 진행한다") {
                    // given
                    userRepository.saveAndFlush(userFixture())
                    val request = loginWithChallengeRequestFixture(mockMvc, jsonMapper, tokens)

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
                    val request = loginWithChallengeRequestFixture(
                        mockMvc,
                        jsonMapper,
                        tokens,
                        SocialProvider.GOOGLE,
                    ) { issuer("accounts.google.com") }

                    // when
                    val response = login(request)

                    // then
                    response.status shouldBe HttpStatus.OK.value()
                }

                test("조회한 공개키를 다음 로그인에서 재사용한다") {
                    // given
                    userRepository.saveAndFlush(userFixture())
                    val request = loginWithChallengeRequestFixture(mockMvc, jsonMapper, tokens)
                    login(request).status shouldBe HttpStatus.OK.value()
                    clearMocks(
                        restOperations,
                        answers = false,
                    )

                    // when
                    val response = login(
                        loginWithChallengeRequestFixture(mockMvc, jsonMapper, tokens),
                    )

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
                    val request = loginWithChallengeRequestFixture(
                        mockMvc,
                        jsonMapper,
                        tokens,
                        socialId = "new-social-user",
                    )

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
                        val request = loginWithChallengeRequestFixture(
                            mockMvc,
                            jsonMapper,
                            tokens,
                            customize = customize,
                        )

                        // when
                        val response = login(request)

                        // then
                        assertError(response, ErrorCode.INVALID_ID_TOKEN)
                    }
                }

                test("JWT 형식이 아니면 401 INVALID_ID_TOKEN을 반환한다") {
                    val response = login(
                        loginWithChallengeRequestFixture(
                            mockMvc,
                            jsonMapper,
                            tokens,
                            idTokenOverride = "not-a-jwt",
                        ),
                    )

                    assertError(response, ErrorCode.INVALID_ID_TOKEN)
                }

                test("서명이 위조됐으면 401 INVALID_ID_TOKEN을 반환한다") {
                    val response = login(
                        loginWithChallengeRequestFixture(
                            mockMvc,
                            jsonMapper,
                            tokens,
                            idTokenOverride = tokens.invalidSignatureToken(),
                        ),
                    )

                    assertError(response, ErrorCode.INVALID_ID_TOKEN)
                }

                test("허용하지 않은 서명 알고리즘이면 401 INVALID_ID_TOKEN을 반환한다") {
                    val response = login(
                        loginWithChallengeRequestFixture(
                            mockMvc,
                            jsonMapper,
                            tokens,
                            algorithm = JWSAlgorithm.RS512,
                        ),
                    )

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
                    val request = loginWithChallengeRequestFixture(
                        mockMvc,
                        jsonMapper,
                        tokens,
                        idTokenOverride = tokens.unknownKeyToken(),
                    )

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
                        val response = login((request as Map<*, *>) + ("loginToken" to "shape-valid-login-token"))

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
                    paths.path("/api/v1/auth/sign-up").has("post") shouldBe true
                    paths.has("/api/v1/auth/signup") shouldBe false
                    paths.has("/api/v1/users") shouldBe false
                    schema.path("required").toList().map { it.asString() }
                        .shouldContainExactlyInAnyOrder("provider", "idToken", "loginToken")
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

            test("기존 회원의 토큰 발급에 실패해도 소비한 로그인 시도는 다시 쓸 수 없다") {
                signUpAndGetAccessToken("known-token-failure", "수달")
                val request = socialRequest("known-token-failure")
                every {
                    accessTokenGenerator.generate(
                        any(),
                        any(),
                        any(),
                    )
                } throws IllegalStateException("Token signing failed")

                assertError(
                    loginForSignUp(request),
                    ErrorCode.INTERNAL_SERVER_ERROR,
                )
                assertError(
                    loginForSignUp(request),
                    ErrorCode.LOGIN_ATTEMPT_INVALID,
                )
            }

            test("앱은 로그인에 사용한 소셜 ID 토큰을 닉네임과 함께 다시 제출한다") {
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

            test("로그인 API를 거치지 않아도 유효한 소셜 토큰을 서버에서 검증하고 가입한다") {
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
                val token = tokens.idToken { expirationTime(Date.from(Instant.now().minusSeconds(3600))) }

                assertError(
                    signUp(requestWithToken(token)),
                    ErrorCode.INVALID_ID_TOKEN,
                )
            }

            test("다른 앱의 소셜 ID 토큰은 거절한다") {
                assertError(
                    signUp(requestWithToken(tokens.idToken { audience("another-client") })),
                    ErrorCode.INVALID_ID_TOKEN,
                )
            }

            test("소셜 제공자와 토큰 발급자가 다르면 거절한다") {
                assertError(
                    signUp(requestWithToken(tokens.idToken { issuer("https://other.example") })),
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
            beforeEach {
                reset(userRepository, refreshTokenRepository)
                clearMocks(challengeServiceSpy)
            }
            afterEach {
                reset(userRepository, refreshTokenRepository)
                clearMocks(challengeServiceSpy)
            }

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

            test("로그인 시작 시 트랜잭션의 연결 장애는 503, 설정 오류는 500으로 응답한다") {
                val path = "/api/v1/auth/login/start"
                val request = mapOf("provider" to "KAKAO")
                every { challengeServiceSpy.issue(any()) } throws CannotCreateTransactionException(
                    "Cannot begin transaction",
                    SQLTransientConnectionException(),
                )
                assertDefaultError(submitChallengeRequest(path, request), ErrorCode.SERVICE_UNAVAILABLE)

                every { challengeServiceSpy.issue(any()) } throws CannotCreateTransactionException(
                    "Transaction configuration error",
                    IllegalStateException(),
                )
                assertDefaultError(submitChallengeRequest(path, request), ErrorCode.INTERNAL_SERVER_ERROR)
            }

            test("로그인 중 회원 저장소에 연결할 수 없으면 공통 503으로 응답한다") {
                doThrow(DataAccessResourceFailureException("DB unavailable"))
                    .`when`(userRepository).findBySocialProviderAndSocialId(SocialProvider.KAKAO, socialId)

                assertDefaultError(login(socialRequest(socialId)), ErrorCode.SERVICE_UNAVAILABLE)
            }

            test("가입 여부 확인 뒤 탈퇴한 회원은 새 로그인 시도를 요구한다") {
                // 첫 조회에만 탈퇴 직전 회원을 반환한다. 뒤이어 락을 잡는 실제 조회에서는 회원이 사라진 상태다.
                doReturn(userFixture()).`when`(userRepository).findBySocialProviderAndSocialId(SocialProvider.KAKAO, socialId)
                val request = socialRequest(socialId)

                assertDefaultError(login(request), ErrorCode.LOGIN_ATTEMPT_INVALID)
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
                val response = mockMvc.post("/api/v1/auth/withdrawal") {
                    contentType = MediaType.APPLICATION_JSON
                    content = jsonMapper.writeValueAsString(
                        mapOf(
                            "reason" to "NOT_USING",
                            "confirmed" to true,
                        ),
                    )
                }.andReturn().response

                assertError(response, ErrorCode.UNAUTHORIZED)
            }

            test("회원은 soft delete하고 모든 로그인 세션을 폐기한다") {
                val first = signUpAndGetTokens(
                    "withdraw-account",
                    provider = SocialProvider.GOOGLE,
                )
                val originalUser = userRepository.findAll().single()
                val second = tokenResponse(
                    loginSocialAccount("withdraw-account", SocialProvider.GOOGLE),
                    signedIn = true,
                )

                val response = withdraw(first.accessToken)

                response.status shouldBe 200
                body(response).path("data").path("revocationStatus").asString() shouldBe "NOT_REQUIRED"
                val row = jdbcTemplate.queryForMap("select * from users where id = ?", originalUser.id)
                (row["deleted_at"] != null) shouldBe true
                row["social_id"] shouldBe null
                row["nickname_key"] shouldBe null
                me(second.accessToken).status shouldBe 401
                refresh(first.refreshToken).status shouldBe 401
                refresh(second.refreshToken).status shouldBe 401

                val rejoined = signUpAndGetTokens(
                    "withdraw-account",
                    provider = SocialProvider.GOOGLE,
                )
                val rejoinedId = body(me(rejoined.accessToken)).path("data").path("id").asString()
                (rejoinedId != originalUser.id) shouldBe true
            }

            test("탈퇴 안내를 확인하지 않으면 400이며 회원을 유지한다") {
                val original = signUpAndGetTokens("unconfirmed")

                val response = withdraw(
                    original.accessToken,
                    confirmed = false,
                )

                assertError(response, ErrorCode.WITHDRAWAL_CONFIRMATION_REQUIRED)
                me(original.accessToken).status shouldBe 200
            }

            test("기타 사유는 15~300자이며 이모지를 UTF-16 길이로 과도하게 제한하지 않는다") {
                val original = signUpAndGetTokens(
                    "withdraw-detail",
                    provider = SocialProvider.GOOGLE,
                )
                assertError(
                    withdraw(
                        original.accessToken,
                        reason = "OTHER",
                        detail = "짧은 사유",
                    ),
                    ErrorCode.WITHDRAWAL_DETAIL_INVALID,
                )

                val response = withdraw(
                    original.accessToken,
                    reason = "OTHER",
                    detail = "😀".repeat(200),
                )

                response.status shouldBe 200
            }

            test("Kakao 연결 해제가 실패해도 탈퇴는 유지하고 재가입은 막는다") {
                val original = signUpAndGetTokens("kakao-pending")
                every {
                    restOperations.postForObject(
                        KakaoOAuthClient.UNLINK_ENDPOINT,
                        any(),
                        JsonNode::class.java,
                    )
                } throws
                    ResourceAccessException("unavailable")

                val response = withdraw(original.accessToken)

                response.status shouldBe 200
                body(response).path("data").path("revocationStatus").asString() shouldBe "PENDING"
                userRepository.count() shouldBe 0L
                assertError(
                    loginSocialAccount("kakao-pending"),
                    ErrorCode.WITHDRAWAL_PENDING,
                )
            }

            test("이미 해제된 Kakao 계정의 -101 응답은 멱등하게 완료 처리한다") {
                val original = signUpAndGetTokens("kakao-unlinked")
                // JDBC가 다음 마이크로초로 올림하는 시각에도 작업을 즉시 시작해야 한다.
                val now = clock.instant()
                clock.advance(
                    Duration.between(
                        now,
                        now.truncatedTo(ChronoUnit.MICROS).plusNanos(700),
                    ),
                )
                every {
                    restOperations.postForObject(
                        KakaoOAuthClient.UNLINK_ENDPOINT,
                        any(),
                        JsonNode::class.java,
                    )
                } throws
                    HttpClientErrorException.create(
                        HttpStatus.BAD_REQUEST,
                        "",
                        HttpHeaders(),
                        "{\"code\":-101}".toByteArray(),
                        StandardCharsets.UTF_8,
                    )

                val response = withdraw(original.accessToken)

                body(response).path("data").path("revocationStatus").asString() shouldBe "COMPLETED"
                unlinkTaskRepository.count() shouldBe 0L
            }

            test("재시도 상한 이후에는 자동 실행을 멈추고 수동 확인 전 재가입을 막는다") {
                val original = signUpAndGetTokens("kakao-manual")
                every {
                    restOperations.postForObject(
                        KakaoOAuthClient.UNLINK_ENDPOINT,
                        any(),
                        JsonNode::class.java,
                    )
                } throws
                    ResourceAccessException("unavailable")
                withdraw(original.accessToken).status shouldBe 200
                val taskId = unlinkTaskRepository.findAll().single().id
                repeat(SocialUnlinkTask.MAX_ATTEMPTS - 1) {
                    clock.advance(Duration.ofHours(2))
                    unlinkProcessor.process(taskId)
                }

                val task = unlinkTaskRepository.findById(taskId).orElseThrow()
                task.status shouldBe UnlinkTaskStatus.MANUAL_REQUIRED
                task.attempts shouldBe SocialUnlinkTask.MAX_ATTEMPTS
                unlinkService.readyTaskIds().shouldNotContain(taskId)
                assertError(
                    loginSocialAccount("kakao-manual"),
                    ErrorCode.WITHDRAWAL_MANUAL_REQUIRED,
                )
                unlinkProcessor.processAfterWithdrawal(listOf(taskId)) shouldBe RevocationStatus.MANUAL_REQUIRED
                verify(exactly = SocialUnlinkTask.MAX_ATTEMPTS) {
                    restOperations.postForObject(
                        KakaoOAuthClient.UNLINK_ENDPOINT,
                        any(),
                        JsonNode::class.java,
                    )
                }
            }

            test("연결 해제 작업을 다른 작업자가 이어받았으면 앱에는 대기로 응답한다") {
                val original = signUpAndGetTokens("lease-transfer")
                every {
                    restOperations.postForObject(
                        KakaoOAuthClient.UNLINK_ENDPOINT,
                        any(),
                        JsonNode::class.java,
                    )
                } answers {
                    clock.advance(Duration.ofSeconds(31))
                    val taskId = unlinkTaskRepository.findAll().single().id
                    requireNotNull(unlinkService.claim(taskId))
                    jsonMapper.readTree("""{"id":"lease-transfer"}""")
                }

                val response = withdraw(original.accessToken)

                response.status shouldBe 200
                body(response).path("data").path("revocationStatus").asString() shouldBe "PENDING"
                unlinkTaskRepository.count() shouldBe 1L
            }

            test("만료된 작업자의 완료가 새 임대의 작업을 지우지 않는다") {
                val original = signUpAndGetTokens("lease-fencing")
                every {
                    restOperations.postForObject(
                        KakaoOAuthClient.UNLINK_ENDPOINT,
                        any(),
                        JsonNode::class.java,
                    )
                } throws
                    ResourceAccessException("unavailable")
                withdraw(original.accessToken)
                val taskId = unlinkTaskRepository.findAll().single().id
                clock.advance(Duration.ofHours(2))
                val previousClaim = requireNotNull(unlinkService.claim(taskId))
                clock.advance(Duration.ofSeconds(31))
                val currentClaim = requireNotNull(unlinkService.claim(taskId))

                unlinkService.complete(previousClaim)

                unlinkTaskRepository.existsById(taskId) shouldBe true
                unlinkService.complete(currentClaim)
                unlinkTaskRepository.existsById(taskId) shouldBe false
                unlinkProcessor.processAfterWithdrawal(listOf(taskId)) shouldBe RevocationStatus.COMPLETED
            }
        }

        context("Apple 로그인과 탈퇴") {
            test("코드 교환용 ES256 서명과 암호화 보관 후 토큰 폐기를 검증한다") {
                val request = slot<HttpEntity<MultiValueMap<String, String>>>()
                every {
                    restOperations.postForObject(
                        AppleOAuthClient.TOKEN_ENDPOINT,
                        capture(request),
                        JsonNode::class.java,
                    )
                } answers {
                    TransactionSynchronizationManager.isActualTransactionActive() shouldBe false
                    appleTokenResponse("apple-account")
                }
                every {
                    restOperations.postForEntity(
                        AppleOAuthClient.REVOKE_ENDPOINT,
                        any(),
                        Void::class.java,
                    )
                } answers {
                    TransactionSynchronizationManager.isActualTransactionActive() shouldBe false
                    ResponseEntity.ok().build()
                }

                val original = signUpAndGetTokens(
                    "apple-account",
                    provider = SocialProvider.APPLE,
                )
                request.captured.body?.containsKey("redirect_uri") shouldBe false
                val clientSecret = SignedJWT.parse(requireNotNull(request.captured.body?.getFirst("client_secret")))
                clientSecret.verify(ECDSAVerifier(TestOAuthCredentials.applePublicKey)) shouldBe true
                clientSecret.header.algorithm.name shouldBe "ES256"
                val credential = credentialRepository.findAll().single()
                credential.encryptedRefreshToken.startsWith("v1.") shouldBe true
                (credential.encryptedRefreshToken.contains("apple-provider-refresh")) shouldBe false

                val response = withdraw(original.accessToken)

                body(response).path("data").path("revocationStatus").asString() shouldBe "COMPLETED"
                credentialRepository.count() shouldBe 0L
                unlinkTaskRepository.count() shouldBe 0L
            }

            test("자격증명이 없는 기존 Apple 회원은 수동 해제 확인 전 로그인과 직접 재가입을 막는다") {
                val socialId = "legacy-apple"
                every {
                    restOperations.postForObject(
                        AppleOAuthClient.TOKEN_ENDPOINT,
                        any(),
                        JsonNode::class.java,
                    )
                } returns appleTokenResponse(socialId)
                val original = signUpAndGetTokens(
                    socialId,
                    provider = SocialProvider.APPLE,
                )
                credentialRepository.deleteAllInBatch()

                val response = withdraw(original.accessToken)

                response.status shouldBe 200
                body(response).path("data").path("revocationStatus").asString() shouldBe "MANUAL_REQUIRED"
                body(response).path("data").path("revocationUrl").asString() shouldBe "https://support.apple.com/102571"
                val task = unlinkTaskRepository.findAll().single()
                task.status shouldBe UnlinkTaskStatus.MANUAL_REQUIRED
                unlinkService.readyTaskIds().shouldNotContain(task.id)
                assertError(
                    loginSocialAccount(socialId, SocialProvider.APPLE),
                    ErrorCode.WITHDRAWAL_MANUAL_REQUIRED,
                )
                val request = loginWithChallengeRequestFixture(
                    mockMvc,
                    jsonMapper,
                    tokens,
                    SocialProvider.APPLE,
                    socialId,
                )
                val signUp = mockMvc.post("/api/v1/auth/sign-up") {
                    contentType = MediaType.APPLICATION_JSON
                    content = jsonMapper.writeValueAsString(signUpRequestFixture(request))
                }.andReturn().response
                assertError(signUp, ErrorCode.WITHDRAWAL_MANUAL_REQUIRED)
                userRepository.count() shouldBe 0L
                verify(exactly = 1) {
                    restOperations.postForObject(
                        AppleOAuthClient.TOKEN_ENDPOINT,
                        any(),
                        JsonNode::class.java,
                    )
                }
            }

            test("Apple 코드 교환 중 탈퇴한 회원에게 새 로그인 시도를 요청한다") {
                val socialId = "withdraw-during-login"
                every {
                    restOperations.postForObject(
                        AppleOAuthClient.TOKEN_ENDPOINT,
                        any(),
                        JsonNode::class.java,
                    )
                } returns appleTokenResponse(socialId)
                val original = signUpAndGetTokens(
                    socialId,
                    provider = SocialProvider.APPLE,
                )
                every {
                    restOperations.postForEntity(
                        AppleOAuthClient.REVOKE_ENDPOINT,
                        any(),
                        Void::class.java,
                    )
                } returns ResponseEntity.ok().build()
                every {
                    restOperations.postForObject(
                        AppleOAuthClient.TOKEN_ENDPOINT,
                        any(),
                        JsonNode::class.java,
                    )
                } answers {
                    withdraw(original.accessToken).status shouldBe 200
                    appleTokenResponse(socialId)
                }

                assertError(
                    loginSocialAccount(socialId, SocialProvider.APPLE),
                    ErrorCode.LOGIN_ATTEMPT_INVALID,
                )
            }

            listOf("id_token", "refresh_token").forEach { field ->
                test("Apple 코드 교환 응답의 $field 값이 누락되거나 문자열이 아니면 가입을 저장하지 않는다") {
                    val socialId = "apple-incomplete"
                    val login = loginWithChallengeRequestFixture(
                        mockMvc,
                        jsonMapper,
                        tokens,
                        SocialProvider.APPLE,
                        socialId,
                    )
                    val payload = jsonMapper.writeValueAsString(signUpRequestFixture(login))
                    val validResponse = jsonMapper.createObjectNode()
                        .put("id_token", tokens.idToken(SocialProvider.APPLE, socialId))
                        .put("refresh_token", "provider-refresh")
                    val missing = validResponse.deepCopy().apply { remove(field) }
                    val numeric = validResponse.deepCopy().put(field, 42)
                    for (providerResponse in listOf(missing, numeric)) {
                        every {
                            restOperations.postForObject(
                                AppleOAuthClient.TOKEN_ENDPOINT,
                                any(),
                                JsonNode::class.java,
                            )
                        } returns providerResponse

                        val response = mockMvc.post("/api/v1/auth/sign-up") {
                            contentType = MediaType.APPLICATION_JSON
                            content = payload
                        }.andReturn().response
                        assertError(response, ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
                        userRepository.count() shouldBe 0L
                        credentialRepository.count() shouldBe 0L
                    }
                }
            }

            mapOf(
                """{"error":"invalid_grant"}""" to ErrorCode.INVALID_ID_TOKEN,
                """{"error":"invalid_client","error_description":"invalid_grant"}""" to ErrorCode.SOCIAL_LOGIN_UNAVAILABLE,
            ).forEach { (providerError, expected) ->
                test("Apple 코드 교환 400 응답의 error 필드에 따라 ${expected.name}을 반환한다") {
                    every {
                        restOperations.postForObject(
                            AppleOAuthClient.TOKEN_ENDPOINT,
                            any(),
                            JsonNode::class.java,
                        )
                    } throws HttpClientErrorException.create(
                        HttpStatus.BAD_REQUEST,
                        "",
                        HttpHeaders(),
                        providerError.toByteArray(),
                        StandardCharsets.UTF_8,
                    )
                    val login = loginWithChallengeRequestFixture(
                        mockMvc,
                        jsonMapper,
                        tokens,
                        SocialProvider.APPLE,
                        "apple-error",
                    )
                    val response = mockMvc.post("/api/v1/auth/sign-up") {
                        contentType = MediaType.APPLICATION_JSON
                        content = jsonMapper.writeValueAsString(signUpRequestFixture(login))
                    }.andReturn().response

                    assertError(response, expected)
                    credentialRepository.count() shouldBe 0L
                }
            }

            test("다른 Apple 계정의 코드를 섞으면 401로 거절한다") {
                every {
                    restOperations.postForObject(
                        AppleOAuthClient.TOKEN_ENDPOINT,
                        any(),
                        JsonNode::class.java,
                    )
                } returns appleTokenResponse("other-account")

                val loginRequest = loginWithChallengeRequestFixture(
                    mockMvc,
                    jsonMapper,
                    tokens,
                    SocialProvider.APPLE,
                    "apple-account",
                )
                val response = mockMvc.post("/api/v1/auth/sign-up") {
                    contentType = MediaType.APPLICATION_JSON
                    content = jsonMapper.writeValueAsString(signUpRequestFixture(loginRequest))
                }.andReturn().response

                assertError(response, ErrorCode.INVALID_ID_TOKEN)
                userRepository.count() shouldBe 0L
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

        context("로그인 시작과 nonce 검증") {
            test("신규 계정의 로그인 시도는 회원가입 성공 시 소비하고 탈퇴 뒤에도 재사용할 수 없다") {
                val request = loginWithChallengeRequestFixture(mockMvc, jsonMapper, tokens)

                loginForChallenge(request).status shouldBe 200
                loginChallengeRepository.findAll().single().usedAt shouldBe null
                submitChallengeRequest(
                    "/api/v1/auth/sign-up",
                    signUpRequestFixture(request),
                ).status shouldBe 201
                (loginChallengeRepository.findAll().single().usedAt != null) shouldBe true
                userRepository.delete(userRepository.findAll().single())

                assertChallengeError(
                    submitChallengeRequest(
                        "/api/v1/auth/sign-up",
                        signUpRequestFixture(request),
                    ),
                    ErrorCode.LOGIN_ATTEMPT_INVALID,
                )
                userRepository.count() shouldBe 0L
            }

            test("회원가입에서도 다른 인증 시도의 nonce가 들어간 ID 토큰은 거절한다") {
                val request = loginWithChallengeRequestFixture(mockMvc, jsonMapper, tokens) {
                    claim("nonce", "other-attempt")
                }

                assertChallengeError(
                    submitChallengeRequest(
                        "/api/v1/auth/sign-up",
                        signUpRequestFixture(request),
                    ),
                    ErrorCode.INVALID_ID_TOKEN,
                )
                userRepository.count() shouldBe 0L
                loginChallengeRepository.findAll().single().usedAt shouldBe null
            }

            test("로그인 시작은 오래된 Bearer 헤더와 무관하게 원문을 반환하고 DB에는 해시만 남긴다") {
                val issuedAt = Instant.parse("2026-01-01T00:00:00.123456789Z")
                clock.advance(
                    Duration.between(
                        clock.instant(),
                        issuedAt,
                    ),
                )
                val challenge = issueLoginChallenge()
                val stored = loginChallengeRepository.findAll().single()

                stored.loginTokenHash shouldBe RandomTokenGenerator.hash(challenge.path("loginToken").asString())
                stored.nonceHash shouldBe RandomTokenGenerator.hash(challenge.path("nonce").asString())
                stored.usedAt shouldBe null
                userRepository.count() shouldBe 0L
                stored.expiresAt shouldBe Instant.parse("2026-01-01T00:05:00.123456Z")
                Instant.parse(challenge.path("expiresAt").asString()) shouldBe stored.expiresAt
            }

            test("다른 제공자에게 발급한 로그인 시도는 사용할 수 없다") {
                val challenge = issueLoginChallenge()
                val token = tokens.idToken(SocialProvider.GOOGLE) {
                    claim(
                        "nonce",
                        challenge.path("nonce").asString(),
                    )
                }

                assertChallengeError(
                    loginForChallenge(
                        loginRequestFixture(
                            token,
                            "GOOGLE",
                            challenge.path("loginToken").asString(),
                        ),
                    ),
                    ErrorCode.LOGIN_ATTEMPT_INVALID,
                )
            }

            mapOf<String, Any?>(
                "누락" to null,
                "다른 값" to "another-attempt",
                "문자열이 아닌 값" to 123,
            ).forEach { (case, nonce) ->
                test("ID 토큰 nonce가 ${case}이면 서명이 맞아도 거절한다") {
                    val request = loginWithChallengeRequestFixture(mockMvc, jsonMapper, tokens) {
                        claim("nonce", nonce)
                    }

                    assertChallengeError(
                        loginForChallenge(request),
                        ErrorCode.INVALID_ID_TOKEN,
                    )
                    loginChallengeRepository.findAll().single().usedAt shouldBe null
                }
            }

            test("검증을 마친 로그인 시도는 사용 처리하고 재전송을 거절한다") {
                userRepository.saveAndFlush(userFixture())
                val request = loginWithChallengeRequestFixture(mockMvc, jsonMapper, tokens)

                loginForChallenge(request).status shouldBe 200
                assertChallengeError(
                    loginForChallenge(request),
                    ErrorCode.LOGIN_ATTEMPT_INVALID,
                )
                (loginChallengeRepository.findAll().single().usedAt != null) shouldBe true
                userRepository.count() shouldBe 1L
            }

            test("같은 로그인 시도를 동시에 보내도 한 요청만 성공한다") {
                userRepository.saveAndFlush(userFixture())
                val request = loginWithChallengeRequestFixture(mockMvc, jsonMapper, tokens)
                val start = CountDownLatch(1)
                val executor = Executors.newFixedThreadPool(2)
                try {
                    val results = (1..2).map {
                        executor.submit(
                            Callable {
                                start.await()
                                loginForChallenge(request).status
                            },
                        )
                    }
                    start.countDown()

                    results.map { it.get(10, TimeUnit.SECONDS) }.sorted() shouldBe listOf(200, 401)
                } finally {
                    executor.shutdownNow()
                }
            }

            test("만료된 로그인 시도는 정상 ID 토큰과 함께 보내도 거절한다") {
                val request = loginWithChallengeRequestFixture(mockMvc, jsonMapper, tokens)
                clock.advance(Duration.ofMinutes(6))

                assertChallengeError(
                    loginForChallenge(request),
                    ErrorCode.LOGIN_ATTEMPT_INVALID,
                )
            }

            test("공개키 검증 중 시도가 만료되면 프로필 입력 전에도 거절한다") {
                // 새 kid의 공개키로 서명 검증을 마친 뒤 만료 시각을 다시 확인한다.
                val freshTokens = OidcTokenFixture()
                val nonce = issueLoginChallenge()
                val stored = loginChallengeRepository.findAll().single()
                val validRequest = loginRequestFixture(
                    freshTokens.idToken {
                        claim(
                            "nonce",
                            nonce.path("nonce").asString(),
                        )
                    },
                    loginToken = nonce.path("loginToken").asString(),
                )
                every {
                    restOperations.exchange(
                        any<RequestEntity<*>>(),
                        String::class.java,
                    )
                } answers {
                    clock.advance(Duration.ofMinutes(6))
                    ResponseEntity.ok(freshTokens.publicKeys)
                }

                assertChallengeError(
                    loginForChallenge(validRequest),
                    ErrorCode.LOGIN_ATTEMPT_INVALID,
                )
                loginChallengeRepository.findById(stored.id).orElseThrow().usedAt shouldBe null
            }

            listOf(
                emptyMap(),
                mapOf("provider" to "NAVER"),
                mapOf("provider" to " "),
            ).forEachIndexed { index, body ->
                test("로그인 시작 요청의 잘못된 provider $index 검증") {
                    assertChallengeError(
                        submitChallengeRequest("/api/v1/auth/login/start", body),
                        ErrorCode.INVALID_INPUT,
                    )
                }
            }

            test("로그인 요청의 loginToken 누락은 400으로 구분한다") {
                assertChallengeError(
                    submitChallengeRequest(
                        "/api/v1/auth/login",
                        mapOf(
                            "provider" to "KAKAO",
                            "idToken" to "x",
                        ),
                    ),
                    ErrorCode.INVALID_INPUT,
                )
            }
        }

        context("API 오류 로그") {
            test("닉네임의 DB 중복 오류도 저장값이나 SQL 바인딩값을 별도로 기록하지 않는다") {
                val firstRequest = loginWithChallengeRequestFixture(
                    mockMvc,
                    jsonMapper,
                    tokens,
                    socialId = "first-account",
                )
                submitChallengeRequest(
                    "/api/v1/auth/sign-up",
                    signUpRequestFixture(firstRequest, "중복 로그 확인"),
                ).status shouldBe 201
                val loginRequest = loginWithChallengeRequestFixture(
                    mockMvc,
                    jsonMapper,
                    tokens,
                    socialId = "second-account",
                )
                val signUpRequest = signUpRequestFixture(loginRequest, "중복 로그 확인")
                val databaseLogger = LoggerFactory.getLogger("org.hibernate.orm.jdbc.error") as Logger
                val databaseLogs = ListAppender<ILoggingEvent>().apply { start() }
                databaseLogger.addAppender(databaseLogs)
                try {
                    val logs = captureFailureLogs {
                        assertChallengeError(
                            submitChallengeRequest("/api/v1/auth/sign-up", signUpRequest),
                            ErrorCode.NICKNAME_TAKEN,
                        )
                    }

                    logs.size shouldBe 1
                    logs.single().formattedMessage.shouldNotContain(loginRequest.idToken)
                    logs.single().formattedMessage.shouldNotContain("중복 로그 확인")
                    databaseLogs.list.size shouldBe 0
                    databaseLogger.effectiveLevel shouldBe ch.qos.logback.classic.Level.OFF
                    (LoggerFactory.getLogger("org.hibernate.orm.jdbc.bind") as Logger).effectiveLevel shouldBe ch.qos.logback.classic.Level.OFF
                } finally {
                    databaseLogger.detachAppender(databaseLogs)
                    databaseLogs.stop()
                }
            }

            test("ID 토큰 오류는 원문 토큰이나 외부 예외 메시지 없이 한 번 기록한다") {
                val secret = "id-token-must-not-be-logged"
                val request = loginWithChallengeRequestFixture(
                    mockMvc,
                    jsonMapper,
                    tokens,
                    idTokenOverride = secret,
                )

                val logs = captureFailureLogs {
                    assertChallengeError(
                        loginForChallenge(request),
                        ErrorCode.INVALID_ID_TOKEN,
                    )
                }

                logs.size shouldBe 1
                logs.single().formattedMessage.shouldNotContain(secret)
                logs.single().throwableProxy shouldBe null
                logs.single().keyValuePairs.first { it.key == "error.code" }.value shouldBe "INVALID_ID_TOKEN"
            }

            test("공개키 장애는 503과 호출 스택을 남기되 외부 비밀 메시지는 제거한다") {
                val secret = "provider-secret-must-not-be-logged"
                val request = loginWithChallengeRequestFixture(
                    mockMvc,
                    jsonMapper,
                    tokens,
                    idTokenOverride = tokens.unknownKeyToken(),
                )
                every {
                    restOperations.exchange(
                        any<RequestEntity<*>>(),
                        String::class.java,
                    )
                } throws ResourceAccessException(secret)

                val logs = captureFailureLogs {
                    assertChallengeError(
                        loginForChallenge(request),
                        ErrorCode.SOCIAL_LOGIN_UNAVAILABLE,
                    )
                }

                logs.size shouldBe 1
                logs.single().formattedMessage.shouldNotContain(secret)
                generateSequence(logs.single().throwableProxy) { it.cause }.forEach { cause ->
                    cause.message.shouldNotContain(secret)
                    (cause.stackTraceElementProxyArray.isNotEmpty()) shouldBe true
                }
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
        return loginWithChallengeRequestFixture(
            mockMvc,
            jsonMapper,
            tokens,
            socialId = socialId,
        )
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
        return signUpRequestFixture(
            loginWithChallengeRequestFixture(
                mockMvc,
                jsonMapper,
                tokens,
                idTokenOverride = idToken,
            ),
        )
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
            content = jsonMapper.writeValueAsString(
                loginWithChallengeRequestFixture(mockMvc, jsonMapper, tokens, provider, socialId),
            )
        }.andReturn().response
    }

    private fun signUpAndGetTokens(
        socialId: String,
        nickname: String = "테스트 회원",
        provider: SocialProvider = SocialProvider.KAKAO,
    ): TokenResponse {
        val loginRequest = loginWithChallengeRequestFixture(mockMvc, jsonMapper, tokens, provider, socialId)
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

    private fun withdraw(
        accessToken: String,
        reason: String = "NOT_USING",
        detail: String? = null,
        confirmed: Boolean = true,
    ): MockHttpServletResponse {
        return mockMvc.post("/api/v1/auth/withdrawal") {
            header(
                HttpHeaders.AUTHORIZATION,
                "Bearer $accessToken",
            )
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(
                mapOf(
                    "reason" to reason,
                    "detail" to detail,
                    "confirmed" to confirmed,
                ),
            )
        }.andReturn().response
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

    private fun appleTokenResponse(
        socialId: String,
    ): JsonNode {
        return jsonMapper.readTree(
            jsonMapper.writeValueAsString(
                mapOf(
                    "id_token" to tokens.idToken(SocialProvider.APPLE, socialId),
                    "refresh_token" to "apple-provider-refresh",
                ),
            ),
        )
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

    private fun issueLoginChallenge(): JsonNode {
        val response = mockMvc.post("/api/v1/auth/login/start") {
            contentType = MediaType.APPLICATION_JSON
            header("Authorization", "Bearer stale-token")
            content = "{\"provider\":\"KAKAO\"}"
        }.andReturn().response
        response.status shouldBe 200

        return jsonMapper.readTree(response.contentAsString).path("data")
    }

    private fun loginForChallenge(
        body: Any,
    ): MockHttpServletResponse {
        return submitChallengeRequest("/api/v1/auth/login", body)
    }

    private fun submitChallengeRequest(
        path: String,
        body: Any,
    ): MockHttpServletResponse {
        return mockMvc.post(path) {
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(body)
        }.andReturn().response
    }

    private fun assertChallengeError(
        response: MockHttpServletResponse,
        error: ErrorCode,
    ) {
        response.status shouldBe error.status.value()
        jsonMapper.readTree(response.contentAsString).path("code").asString() shouldBe error.code
    }

    private fun captureFailureLogs(
        operation: () -> Unit,
    ): List<ILoggingEvent> {
        val logger = LoggerFactory.getLogger(GlobalExceptionHandler::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            operation()
            return appender.list.toList()
        } finally {
            logger.detachAppender(appender)
            appender.stop()
        }
    }
}
