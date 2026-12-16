package proov.domain.auth.controller

import com.nimbusds.jose.JWSAlgorithm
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
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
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
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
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
import proov.domain.auth.component.RandomTokenGenerator
import proov.domain.auth.dto.TokenRefreshResult
import proov.domain.auth.dto.request.LoginRequest
import proov.domain.auth.dto.request.SignUpRequest
import proov.domain.auth.dto.response.TokenResponse
import proov.domain.auth.entity.RefreshToken
import proov.domain.auth.repository.RefreshTokenRepository
import proov.domain.auth.scheduler.RefreshTokenScheduler
import proov.domain.auth.service.RefreshTokenService
import proov.domain.user.enums.SocialProvider
import proov.domain.user.repository.UserRepository
import proov.domain.user.service.UserService
import proov.fixtures.OidcTokenFixture
import proov.fixtures.loginRequestFixture
import proov.fixtures.signUpRequestFixture
import proov.fixtures.userFixture
import proov.global.auth.jwt.components.AccessTokenGenerator
import proov.global.exception.ErrorCode
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.nio.charset.StandardCharsets
import java.sql.SQLException
import java.sql.SQLTransientConnectionException
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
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
    @Autowired private val refreshTokenService: RefreshTokenService,
    @Autowired private val clock: AdjustableClock,
) : IntegrationSpec() {

    @field:MockitoSpyBean
    private lateinit var userRepository: UserRepository

    @field:MockitoSpyBean
    private lateinit var refreshTokenRepository: RefreshTokenRepository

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
        }

        context("POST /api/v1/auth/login") {
            context("등록된 회원") {
                SocialProvider.entries.forEach { provider ->
                    test("${provider.name} 계정으로 로그인하면 회원 IDX를 담은 Access Token을 반환한다") {
                        // given
                        val user = userRepository.saveAndFlush(userFixture(provider))
                        val request = loginRequestFixture(
                            tokens.idToken(provider),
                            provider.name,
                        )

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
                    val request = loginRequestFixture(
                        tokens.idToken(),
                        provider = "kakao",
                    )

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
                    val idToken = tokens.idToken(SocialProvider.GOOGLE) { issuer("accounts.google.com") }

                    // when
                    val response = login(
                        loginRequestFixture(
                            idToken,
                            provider = "GOOGLE",
                        ),
                    )

                    // then
                    response.status shouldBe HttpStatus.OK.value()
                }

                test("조회한 공개키를 다음 로그인에서 재사용한다") {
                    // given
                    userRepository.saveAndFlush(userFixture())
                    val request = loginRequestFixture(tokens.idToken())
                    login(request).status shouldBe HttpStatus.OK.value()
                    clearMocks(
                        restOperations,
                        answers = false,
                    )

                    // when
                    val response = login(request)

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
                    every {
                        restOperations.exchange(
                            any<RequestEntity<*>>(),
                            String::class.java,
                        )
                    } throws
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
                    paths.path("/api/v1/users").has("post") shouldBe true
                    paths.has("/api/v1/auth/sign-up") shouldBe false
                    paths.has("/api/v1/auth/signup") shouldBe false
                    schema.path("required").toList().map { it.asString() }
                        .shouldContainExactlyInAnyOrder("provider", "idToken")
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

        context("POST /api/v1/users") {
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

            listOf("/api/v1/auth/sign-up", "/api/v1/auth/signup").forEach { path ->
                test("호환 경로 $path 에서도 같은 입력을 검증하고 회원을 생성한다") {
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
            }

            test("가입할 때 보낸 기기 시간대를 저장하고 생략하면 비워 둔다") {
                val zonedSignUp = signUp(signUpBody("zoned-account", "시간대 회원", "America/New_York"))
                val plainAccessToken = signUpAndGetAccessToken("plain-account", "기본 회원")

                zonedSignUp.status shouldBe 201
                data(me(data(zonedSignUp).path("accessToken").asString())).path("timeZone").asString() shouldBe "America/New_York"
                val plainProfile = data(me(plainAccessToken))
                plainProfile.properties().map { it.key }.toSet() shouldBe setOf("id", "nickname", "timeZone", "profilePhoto")
                plainProfile.path("timeZone").isNull shouldBe true
            }

            listOf("Mars/Olympus", "+09:00", "").forEach { timeZone ->
                test("가입할 때 IANA 지역 이름이 아닌 시간대 '$timeZone' 을 보내면 회원을 만들지 않는다") {
                    assertError(signUp(signUpBody("invalid-zone-account", "시간대 회원", timeZone)), ErrorCode.INVALID_INPUT)
                    userRepository.count() shouldBe 0L
                }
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

            listOf("/api/v1/auth/login", "/api/v1/users", "/api/v1/auth/sign-up", "/api/v1/auth/signup").forEach { path ->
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

        context("PATCH /api/v1/users/me") {
            test("공백을 정리한 닉네임으로 바꿔 ID와 닉네임을 반환하고 이전 닉네임은 바로 사용할 수 있다") {
                val accessToken = signUpAndGetAccessToken("update-account", "기존 이름")
                val userId = data(me(accessToken)).path("id").asString()

                val response = updateNickname(accessToken, "  갱신   이름  ")

                response.status shouldBe 200
                val profile = data(response)
                profile.properties().map { it.key }.toSet() shouldBe setOf("id", "nickname", "timeZone", "profilePhoto")
                profile.path("id").asString() shouldBe userId
                profile.path("nickname").asString() shouldBe "갱신 이름"
                data(me(accessToken)).path("nickname").asString() shouldBe "갱신 이름"
                data(availability("기존 이름")).path("available").asBoolean() shouldBe true
                data(availability("갱신 이름")).path("available").asBoolean() shouldBe false
            }

            test("시간대만 보내면 닉네임은 그대로 두고 기기 시간대를 저장한다") {
                val accessToken = signUpAndGetAccessToken("zone-account", "기존 이름")

                val response = updateProfile(accessToken, mapOf("timeZone" to "Europe/Rome"))

                response.status shouldBe 200
                data(response).path("nickname").asString() shouldBe "기존 이름"
                data(response).path("timeZone").asString() shouldBe "Europe/Rome"
                data(me(accessToken)).path("timeZone").asString() shouldBe "Europe/Rome"
                updateNickname(accessToken, "새 이름").status shouldBe 200
                data(me(accessToken)).path("timeZone").asString() shouldBe "Europe/Rome"
            }

            test("닉네임과 시간대를 함께 보내면 둘 다 바꾸고 닉네임이 중복이면 시간대도 바꾸지 않는다") {
                signUpAndGetAccessToken("taken-account", "쓰는 이름")
                val accessToken = signUpAndGetAccessToken("both-account", "기존 이름")

                val response = updateProfile(accessToken, mapOf("nickname" to "새 이름", "timeZone" to "Asia/Tokyo"))

                response.status shouldBe 200
                data(response).path("nickname").asString() shouldBe "새 이름"
                data(response).path("timeZone").asString() shouldBe "Asia/Tokyo"
                val rejected = updateProfile(accessToken, mapOf("nickname" to "쓰는 이름", "timeZone" to "Europe/Rome"))
                assertError(rejected, ErrorCode.NICKNAME_TAKEN)
                data(me(accessToken)).path("timeZone").asString() shouldBe "Asia/Tokyo"
            }

            test("IANA 지역 이름이 아닌 시간대는 400으로 거절하고 저장된 시간대를 유지한다") {
                val accessToken = signUpAndGetAccessToken("invalid-zone-account", "내 이름")
                updateProfile(accessToken, mapOf("timeZone" to "Asia/Seoul")).status shouldBe 200

                for (timeZone in listOf("Mars/Olympus", "+09:00", "")) {
                    assertError(updateProfile(accessToken, mapOf("timeZone" to timeZone)), ErrorCode.INVALID_INPUT)
                    assertError(updateProfile(accessToken, mapOf("nickname" to "새 이름", "timeZone" to timeZone)), ErrorCode.INVALID_INPUT)
                }
                data(me(accessToken)).path("timeZone").asString() shouldBe "Asia/Seoul"
                data(me(accessToken)).path("nickname").asString() shouldBe "내 이름"
            }

            test("시간대를 저장하면 그 회원의 오늘을 새 시간대로 계산해 공약 시작일을 판정한다") {
                val accessToken = signUpAndGetAccessToken("moving-account", "이동한 회원")
                // Access Token은 실제 시각으로 만료를 검사하므로 가입한 뒤에 서버 시각만 이틀 뒤 16:00Z로 옮긴다.
                // 이 시각에 로스앤젤레스는 같은 날 아침이고 한국은 이미 다음 날 새벽이다.
                val requestedAt = Instant.now().truncatedTo(ChronoUnit.DAYS).plus(Duration.ofHours(64))
                clock.reset(requestedAt)
                val losAngelesToday = requestedAt.atZone(ZoneId.of("America/Los_Angeles")).toLocalDate()
                val groupResponse = postWithToken("/api/v1/groups", accessToken, mapOf("name" to "함께 실천", "capacity" to 2))
                val promiseBody = mapOf(
                    "groupId" to data(groupResponse).path("groupId").asString(),
                    "title" to "책 읽기",
                    "weeklyTargetDays" to 7,
                    "dailyTargetCount" to 1,
                    "startsOn" to losAngelesToday.toString(),
                    "endsOn" to losAngelesToday.plusDays(6).toString(),
                    "verificationMethods" to listOf("TEXT"),
                )

                // 시간대를 저장하기 전에는 한국 날짜가 기준이라 로스앤젤레스의 오늘은 이미 지난 시작일이다.
                assertError(postWithToken("/api/v1/promises", accessToken, promiseBody), ErrorCode.PROMISE_START_DATE_INVALID)
                updateProfile(accessToken, mapOf("timeZone" to "America/Los_Angeles")).status shouldBe 200

                postWithToken("/api/v1/promises", accessToken, promiseBody).status shouldBe 201
            }

            test("현재 닉네임을 다시 보내거나 표기만 바꿔도 성공한다") {
                val accessToken = signUpAndGetAccessToken("same-account", "Foo")
                updateNickname(accessToken, "Foo").status shouldBe 200

                val response = updateNickname(accessToken, "ＦＯＯ")

                response.status shouldBe 200
                data(response).path("nickname").asString() shouldBe "ＦＯＯ"
                userRepository.findAll().single().nicknameKey shouldBe "foo"
            }

            test("다른 회원이 사용 중인 닉네임으로는 바꿀 수 없고 기존 닉네임을 유지한다") {
                signUpAndGetAccessToken("taken-account", "ＦＯＯ")
                val accessToken = signUpAndGetAccessToken("update-account", "내 이름")

                assertError(updateNickname(accessToken, "foo"), ErrorCode.NICKNAME_TAKEN)
                data(me(accessToken)).path("nickname").asString() shouldBe "내 이름"
                updateNickname(accessToken, "다른 이름").status shouldBe 200
            }

            test("두 회원이 같은 닉네임으로 동시에 바꾸면 한 회원만 저장한다") {
                val firstAccessToken = signUpAndGetAccessToken("first-account", "첫째")
                val secondAccessToken = signUpAndGetAccessToken("second-account", "둘째")

                parallelStatuses(
                    { updateNickname(firstAccessToken, "함께 선택") },
                    { updateNickname(secondAccessToken, "함께 선택") },
                ).shouldContainExactlyInAnyOrder(200, 409)
                val nicknames = userRepository.findAll().map { it.nickname }
                nicknames.count { it == "함께 선택" } shouldBe 1
                nicknames.count { it in listOf("첫째", "둘째") } shouldBe 1
            }

            test("닉네임 수정과 가입이 같은 닉네임으로 동시에 들어와도 한 회원만 그 닉네임을 갖는다") {
                val accessToken = signUpAndGetAccessToken("update-account", "기존 이름")
                val signUpRequest = request("signup-account", "같은 이름")

                parallelStatuses(
                    { updateNickname(accessToken, "같은 이름") },
                    { signUp(signUpRequest) },
                ).count { it == 409 } shouldBe 1
                userRepository.findAll().count { it.nickname == "같은 이름" } shouldBe 1
            }

            test("가입과 같은 규칙으로 검증하고 실패하면 닉네임을 바꾸지 않는다") {
                val accessToken = signUpAndGetAccessToken("invalid-account", "내 이름")
                val invalidNicknames = linkedMapOf(
                    "   " to ErrorCode.INVALID_INPUT,
                    " ".repeat(100) + "가" to ErrorCode.INVALID_INPUT,
                    "가".repeat(16) to ErrorCode.NICKNAME_LENGTH,
                    "수달😀" to ErrorCode.NICKNAME_EMOJI_NOT_ALLOWED,
                    "수달​" to ErrorCode.NICKNAME_INVALID_CHAR,
                )

                invalidNicknames.forEach { (nickname, errorCode) ->
                    assertError(updateNickname(accessToken, nickname), errorCode)
                }
                assertError(
                    mockMvc.patch("/api/v1/users/me") {
                        header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                        contentType = MediaType.APPLICATION_JSON
                        content = "{}"
                    }.andReturn().response,
                    ErrorCode.INVALID_INPUT,
                )
                data(me(accessToken)).path("nickname").asString() shouldBe "내 이름"
                updateNickname(accessToken, " ".repeat(99) + "가").status shouldBe 200
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                val body = jsonMapper.writeValueAsString(mapOf("nickname" to "수달"))

                assertError(
                    mockMvc.patch("/api/v1/users/me") {
                        contentType = MediaType.APPLICATION_JSON
                        content = body
                    }.andReturn().response,
                    ErrorCode.UNAUTHORIZED,
                )
                assertError(
                    mockMvc.patch("/api/v1/users/me") {
                        with(jwt().jwt { it.subject("missing-user") })
                        contentType = MediaType.APPLICATION_JSON
                        content = body
                    }.andReturn().response,
                    ErrorCode.UNAUTHORIZED,
                )
            }
        }

        context("GET /api/v1/users/me/nickname/availability") {
            test("본인의 현재 닉네임은 표기가 달라도 사용 가능이고 다른 회원의 닉네임은 사용할 수 없다") {
                signUpAndGetAccessToken("other-account", "다른 회원")
                val accessToken = signUpAndGetAccessToken("my-account", "Foo 이름")

                listOf("Foo 이름", "  foo   이름 ", "ＦＯＯ 이름", "새 이름").forEach { nickname ->
                    val response = myNicknameAvailability(accessToken, nickname)
                    response.status shouldBe 200
                    data(response).properties().map { it.key }.toSet() shouldBe setOf("available")
                    data(response).path("available").asBoolean() shouldBe true
                }
                data(myNicknameAvailability(accessToken, "다른 회원")).path("available").asBoolean() shouldBe false
                data(availability("Foo 이름")).path("available").asBoolean() shouldBe false
            }

            test("가입용 조회와 같은 검증 오류를 반환한다") {
                val accessToken = signUpAndGetAccessToken("invalid-account", "내 이름")
                val invalidNicknames = linkedMapOf(
                    "   " to ErrorCode.INVALID_INPUT,
                    " ".repeat(100) + "가" to ErrorCode.INVALID_INPUT,
                    "가".repeat(16) to ErrorCode.NICKNAME_LENGTH,
                    "수달😀" to ErrorCode.NICKNAME_EMOJI_NOT_ALLOWED,
                    "수달​" to ErrorCode.NICKNAME_INVALID_CHAR,
                )

                invalidNicknames.forEach { (nickname, errorCode) ->
                    assertError(myNicknameAvailability(accessToken, nickname), errorCode)
                }
            }

            test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답한다") {
                assertError(
                    mockMvc.get("/api/v1/users/me/nickname/availability") { param("value", "수달") }.andReturn().response,
                    ErrorCode.UNAUTHORIZED,
                )
                assertError(
                    mockMvc.get("/api/v1/users/me/nickname/availability") {
                        with(jwt().jwt { it.subject("missing-user") })
                        param("value", "수달")
                    }.andReturn().response,
                    ErrorCode.UNAUTHORIZED,
                )
            }
        }

        context("인증 저장소 장애 응답") {
            val socialId = "storage-test-account"
            val submittedToken = "storage-refresh-token"

            // 저장소 spy는 평소 실제 JPA 프록시에 위임한다. 장애 응답을 검사하는 동안에만 메서드 하나를 바꾼다.
            beforeEach { reset(userRepository, refreshTokenRepository) }
            afterEach { reset(userRepository, refreshTokenRepository) }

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

            test("로그인 중 회원 저장소에 연결할 수 없으면 공통 503으로 응답한다") {
                doThrow(DataAccessResourceFailureException("DB unavailable"))
                    .`when`(userRepository).findBySocialAccountForUpdate(SocialProvider.KAKAO, socialId)

                assertDefaultError(login(socialRequest(socialId)), ErrorCode.SERVICE_UNAVAILABLE)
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
        return loginRequestFixture(tokens.idToken(socialId = socialId))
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
        return signUpRequestFixture(loginRequestFixture(idToken))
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
        path: String = "/api/v1/users",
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

    private fun updateNickname(
        accessToken: String,
        nickname: String,
    ): MockHttpServletResponse {
        return updateProfile(accessToken, mapOf("nickname" to nickname))
    }

    private fun updateProfile(
        accessToken: String,
        body: Any,
    ): MockHttpServletResponse {
        return mockMvc.patch("/api/v1/users/me") {
            header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(body)
        }.andReturn().response
    }

    private fun postWithToken(
        path: String,
        accessToken: String,
        body: Any,
    ): MockHttpServletResponse {
        return mockMvc.post(path) {
            header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(body)
        }.andReturn().response
    }

    // 기기 시간대를 함께 보내는 가입 요청 본문이다.
    private fun signUpBody(
        socialId: String,
        nickname: String,
        timeZone: String,
    ): Map<String, String> {
        return mapOf(
            "provider" to SocialProvider.KAKAO.name,
            "idToken" to tokens.idToken(socialId = socialId),
            "nickname" to nickname,
            "timeZone" to timeZone,
        )
    }

    private fun myNicknameAvailability(
        accessToken: String,
        nickname: String,
    ): MockHttpServletResponse {
        return mockMvc.get("/api/v1/users/me/nickname/availability") {
            header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
            param("value", nickname)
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
                loginRequestFixture(
                    tokens.idToken(provider, socialId),
                    provider.name,
                ),
            )
        }.andReturn().response
    }

    private fun signUpAndGetTokens(
        socialId: String,
        nickname: String = "테스트 회원",
        provider: SocialProvider = SocialProvider.KAKAO,
    ): TokenResponse {
        val loginRequest = loginRequestFixture(
            tokens.idToken(provider, socialId),
            provider.name,
        )
        val login = mockMvc.post("/api/v1/auth/login") {
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(loginRequest)
        }.andReturn().response
        login.status shouldBe 200

        val response = mockMvc.post("/api/v1/users") {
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
