package proov.domain.user.controller

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jwt.JWTClaimsSet
import com.ninjasquad.springmockk.MockkBean
import com.ninjasquad.springmockk.MockkSpyBean
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldNotBeBlank
import io.mockk.clearMocks
import io.mockk.every
import jakarta.persistence.EntityManager
import java.sql.SQLException
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.time.ZoneId
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.Date
import org.hibernate.exception.ConstraintViolationException
import org.mockito.Mockito
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.reset
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.RequestEntity
import org.springframework.http.ResponseEntity
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.web.client.RestOperations
import proov.common.IntegrationSpec
import proov.common.countStatements
import proov.config.AdjustableClock
import proov.config.AdjustableClockConfig
import proov.domain.auth.dto.request.LoginRequest
import proov.domain.auth.repository.RefreshTokenRepository
import proov.domain.user.component.AnonymousNicknameGenerator
import proov.domain.user.dto.command.UpdateProfileCommand
import proov.domain.user.dto.request.SignUpRequest
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.user.repository.UserRepository
import proov.domain.user.service.UserService
import proov.fixtures.loginRequestFixture
import proov.fixtures.OidcTokenFixture
import proov.fixtures.signUpRequestFixture
import proov.fixtures.UNISSUED_LOGIN_TOKEN
import proov.global.auth.jwt.components.AccessTokenGenerator
import proov.global.exception.ErrorCode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.JsonNode

@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class)
class UserControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val refreshTokenRepository: RefreshTokenRepository,
    @Autowired private val userService: UserService,
    @Autowired private val clock: AdjustableClock,
    @Autowired private val entityManager: EntityManager,
) : IntegrationSpec() {
    @field:MockitoSpyBean
    private lateinit var userRepository: UserRepository

    @field:MockkBean(name = "oidcRestOperations")
    private lateinit var restOperations: RestOperations

    @field:MockkSpyBean
    private lateinit var accessTokenGenerator: AccessTokenGenerator

    @field:MockkSpyBean
    private lateinit var anonymousNicknameGenerator: AnonymousNicknameGenerator

    private val tokens = OidcTokenFixture()

    init {
        beforeTest {
            reset(userRepository)
            clearMocks(anonymousNicknameGenerator)
            clearMocks(accessTokenGenerator)
            clearMocks(restOperations)
            clock.reset()
            every {
                restOperations.exchange(any<RequestEntity<*>>(), String::class.java)
            } answers {
                TransactionSynchronizationManager.isActualTransactionActive() shouldBe false
                ResponseEntity.ok(tokens.publicKeys)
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

            test("로그인 API를 거치지 않아도 로그인 시작에서 받은 값과 유효한 소셜 토큰을 서버에서 검증하고 가입한다") {
                signUp(request("direct-signup")).status shouldBe 201
                userRepository.count() shouldBe 1L
            }

            test("이전 auth 회원가입 경로는 인증 후에도 제공하지 않는다") {
                val accessToken = signUpAndGetAccessToken("registered-account", "가입 회원")

                for (path in listOf("/api/v1/auth/sign-up", "/api/v1/auth/signup")) {
                    assertError(signUp(emptyMap<String, String>(), authorization = "Bearer $accessToken", path = path), ErrorCode.RESOURCE_NOT_FOUND)
                    assertError(signUp(emptyMap<String, String>(), path = path), ErrorCode.UNAUTHORIZED)
                }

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

            test("IANA 이름이 아닌 시간대로는 가입할 수 없다") {
                val signUpRequest = signUpRequestFixture(loginRequestWithAttempt(), timeZone = "+09:00")

                assertError(signUp(signUpRequest), ErrorCode.INVALID_INPUT)
                userRepository.count() shouldBe 0L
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

            listOf(
                User.NICKNAME_UNIQUE_CONSTRAINT to ErrorCode.NICKNAME_TAKEN,
                User.SOCIAL_ACCOUNT_UNIQUE_CONSTRAINT to ErrorCode.ALREADY_SIGNED_UP,
                "uk_other_constraint" to ErrorCode.INTERNAL_SERVER_ERROR,
            ).forEach { (constraintName, expectedErrorCode) ->
                test("가입 저장의 $constraintName 위반은 ${expectedErrorCode.code}로 구분하고 같은 요청으로 다시 가입할 수 있다") {
                    val signUpRequest = request("constraint-account")
                    val integrityFailure = DataIntegrityViolationException(
                        "internal integrity failure",
                        IllegalStateException(
                            "transaction wrapper",
                            ConstraintViolationException("constraint rejected", SQLException("duplicate", "23505"), constraintName),
                        ),
                    )
                    doThrow(integrityFailure).`when`(userRepository).flush()

                    try {
                        val response = signUp(signUpRequest)

                        assertError(response, expectedErrorCode)
                        response.contentAsString.contains("internal integrity failure") shouldBe false
                        userRepository.count() shouldBe 0L
                        refreshTokenRepository.count() shouldBe 0L
                    } finally {
                        reset(userRepository)
                    }

                    // 가입과 로그인 시도의 사용 처리가 함께 롤백되어 같은 요청으로 다시 제출할 수 있다.
                    signUp(signUpRequest).status shouldBe 201
                    userRepository.count() shouldBe 1L
                }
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

        test("공개 닉네임 조회는 가입과 프로필 수정에서 같은 경로와 중복 기준을 사용한다") {
            val accessToken = signUpAndGetAccessToken("shared-account", "Foo 이름")

            for (authorization in listOf(null, "Bearer $accessToken", "Bearer not-a-jwt")) {
                val response = mockMvc.get("/api/v1/nicknames/availability") {
                    authorization?.let { header(HttpHeaders.AUTHORIZATION, it) }
                    param("value", "  ＦＯＯ   이름  ")
                }.andReturn().response

                response.status shouldBe 200
                data(response).path("available").asBoolean() shouldBe false
            }

            // 조회는 전체 서비스의 사용 여부다. 현재 본인의 이름과 표기 변경은 저장 API가 허용한다.
            updateNickname(accessToken, "Foo 이름").status shouldBe 200
            updateNickname(accessToken, "ＦＯＯ 이름").status shouldBe 200
        }

        test("서비스를 직접 호출해도 과도한 원문은 DB에 보내기 전에 거절한다") {
            shouldThrow<proov.global.exception.CustomException> {
                userService.isNicknameAvailable(" ".repeat(100) + "가")
            }.errorCode shouldBe ErrorCode.INVALID_INPUT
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
                profile.properties().map { it.key }.toSet() shouldBe setOf("id", "nickname", "timeZone")
                profile.path("id").asString() shouldBe userId
                profile.path("nickname").asString() shouldBe "갱신 이름"
                data(me(accessToken)).path("nickname").asString() shouldBe "갱신 이름"
                data(availability("기존 이름")).path("available").asBoolean() shouldBe true
                data(availability("갱신 이름")).path("available").asBoolean() shouldBe false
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
                data(availability("내 이름")).path("available").asBoolean() shouldBe false
                assertError(signUp(request("cannot-reuse-account", "내 이름")), ErrorCode.NICKNAME_TAKEN)
                updateNickname(accessToken, "다른 이름").status shouldBe 200
                data(availability("내 이름")).path("available").asBoolean() shouldBe true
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
                for (requestBody in listOf(emptyMap<String, String?>(), mapOf("nickname" to null))) {
                    assertError(
                        mockMvc.patch("/api/v1/users/me") {
                            header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                            contentType = MediaType.APPLICATION_JSON
                            content = jsonMapper.writeValueAsString(requestBody)
                        }.andReturn().response,
                        ErrorCode.INVALID_INPUT,
                    )
                }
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

            test("같은 회원의 동시 수정은 모두 처리하며 마지막 저장 값 하나만 남는다") {
                val accessToken = signUpAndGetAccessToken("same-user-account", "기존 이름")

                parallelStatuses(
                    { updateNickname(accessToken, "첫 번째 이름") },
                    { updateNickname(accessToken, "두 번째 이름") },
                ).shouldContainExactlyInAnyOrder(200, 200)

                val savedNickname = data(me(accessToken)).path("nickname").asString()
                (savedNickname in setOf("첫 번째 이름", "두 번째 이름")) shouldBe true
                data(availability("기존 이름")).path("available").asBoolean() shouldBe true
            }

            test("변경 후 비워진 비교 키는 다른 회원이 회원가입에 바로 사용할 수 있다") {
                val accessToken = signUpAndGetAccessToken("original-account", "ＦＯＯ")
                updateNickname(accessToken, "바뀐 이름").status shouldBe 200

                data(availability("foo")).path("available").asBoolean() shouldBe true
                signUp(request("new-account", "foo")).status shouldBe 201
                data(me(accessToken)).path("nickname").asString() shouldBe "바뀐 이름"
                data(availability("ＦＯＯ")).path("available").asBoolean() shouldBe false
            }

            test("기존 회원도 다른 회원이 변경한 직전 닉네임을 바로 사용할 수 있다") {
                val firstAccessToken = signUpAndGetAccessToken("first-account", "이전 이름")
                val secondAccessToken = signUpAndGetAccessToken("second-account", "다른 이름")
                updateNickname(firstAccessToken, "바뀐 이름").status shouldBe 200

                updateNickname(secondAccessToken, "이전 이름").status shouldBe 200
                assertError(updateNickname(firstAccessToken, "이전 이름"), ErrorCode.NICKNAME_TAKEN)
            }

            test("서로의 현재 닉네임을 동시에 요청하면 교착이나 서버 오류 대신 중복 오류로 응답한다") {
                val firstAccessToken = signUpAndGetAccessToken("first-account", "첫째")
                val secondAccessToken = signUpAndGetAccessToken("second-account", "둘째")

                parallelStatuses(
                    { updateNickname(firstAccessToken, "둘째") },
                    { updateNickname(secondAccessToken, "첫째") },
                ).shouldContainExactlyInAnyOrder(409, 409)
                userRepository.findAll().map { it.nickname }.shouldContainExactlyInAnyOrder("첫째", "둘째")
            }

            listOf(
                User.NICKNAME_UNIQUE_CONSTRAINT to ErrorCode.NICKNAME_TAKEN,
                "uk_other_constraint" to ErrorCode.INTERNAL_SERVER_ERROR,
            ).forEach { (constraintName, expectedErrorCode) ->
                test("프로필 저장의 $constraintName 위반은 ${expectedErrorCode.code}로 구분하고 변경을 롤백한다") {
                    val accessToken = signUpAndGetAccessToken("constraint-account", "기존 이름")
                    val integrityFailure = DataIntegrityViolationException(
                        "internal integrity failure",
                        IllegalStateException(
                            "transaction wrapper",
                            ConstraintViolationException("constraint rejected", SQLException("duplicate", "23505"), constraintName),
                        ),
                    )
                    doThrow(integrityFailure).`when`(userRepository).flush()

                    try {
                        val response = updateNickname(accessToken, "바뀐 이름")

                        assertError(response, expectedErrorCode)
                        response.contentAsString.contains("internal integrity failure") shouldBe false
                        userRepository.findAll().single().nickname shouldBe "기존 이름"
                    } finally {
                        reset(userRepository)
                    }
                }
            }

            test("프로필 저장소 연결 장애는 닉네임 중복이 아닌 503으로 응답한다") {
                val accessToken = signUpAndGetAccessToken("storage-account", "기존 이름")
                val userId = data(me(accessToken)).path("id").asString()
                doThrow(DataAccessResourceFailureException("internal database failure"))
                    .`when`(userRepository).findByIdForUpdate(userId)

                try {
                    val response = updateNickname(accessToken, "바뀐 이름")

                    assertError(response, ErrorCode.SERVICE_UNAVAILABLE)
                    response.contentAsString.contains("internal database failure") shouldBe false
                    userRepository.findAll().single().nickname shouldBe "기존 이름"
                } finally {
                    reset(userRepository)
                }
            }

            test("프로필 UPDATE의 연결 장애도 중복으로 바꾸지 않고 기존 닉네임을 유지한다") {
                val accessToken = signUpAndGetAccessToken("flush-failure-account", "기존 이름")
                doThrow(DataAccessResourceFailureException("internal flush failure")).`when`(userRepository).flush()

                try {
                    val response = updateNickname(accessToken, "바뀐 이름")

                    assertError(response, ErrorCode.SERVICE_UNAVAILABLE)
                    response.contentAsString.contains("internal flush failure") shouldBe false
                    userRepository.findAll().single().nickname shouldBe "기존 이름"
                } finally {
                    reset(userRepository)
                }
            }

            test("보낸 항목만 바꾸고 보내지 않은 닉네임과 시간대는 그대로 둔다") {
                val accessToken = signUpAndGetAccessToken("zoned-account", "내 이름")
                userRepository.findAll().single().timeZone shouldBe null
                // 저장한 시간대가 없으면 날짜 계산에 쓰는 기본 시간대를 알려 준다.
                data(me(accessToken)).path("timeZone").asString() shouldBe "Asia/Seoul"

                // 시간대만 보내면 닉네임은 그대로다.
                val zoned = updateProfile(accessToken, mapOf("timeZone" to "America/New_York"))
                zoned.status shouldBe 200
                data(zoned).path("nickname").asString() shouldBe "내 이름"
                data(zoned).path("timeZone").asString() shouldBe "America/New_York"
                userRepository.findAll().single().timeZone shouldBe ZoneId.of("America/New_York")

                // 닉네임만 보내면 저장된 시간대는 그대로다.
                updateNickname(accessToken, "바뀐 이름").status shouldBe 200
                val user = userRepository.findAll().single()
                user.nickname shouldBe "바뀐 이름"
                user.timeZone shouldBe ZoneId.of("America/New_York")
                data(me(accessToken)).path("timeZone").asString() shouldBe "America/New_York"
            }

            test("닉네임과 시간대를 함께 바꿔도 회원은 한 번만 수정하고 같은 시간대 재전송은 조회만 한다") {
                signUpAndGetAccessToken("profile-update-account", "내 이름")
                val userId = userRepository.findAll().single().id
                val timeZone = ZoneId.of("America/Los_Angeles")
                val command = UpdateProfileCommand.of("새 이름", timeZone)

                // 회원 행 잠금, 닉네임 중복 조회, 회원 수정이 각각 한 번이다.
                entityManager.countStatements { userService.updateProfile(userId, command) } shouldBe 3L

                val user = userRepository.findById(userId).orElseThrow()
                user.nickname shouldBe "새 이름"
                user.timeZone shouldBe timeZone

                // 시간대가 같으면 회원 행만 잠그고 닉네임 중복 조회와 수정을 모두 생략한다.
                val retry = UpdateProfileCommand.of(null, timeZone)
                entityManager.countStatements { userService.updateProfile(userId, retry) } shouldBe 1L
            }

            test("바꿀 항목이 없거나 IANA 이름이 아닌 시간대는 거절하고 기존 값을 유지한다") {
                val accessToken = signUpAndGetAccessToken("invalid-zone-account", "내 이름")

                for (timeZone in listOf("", " ", "+09:00", "UTC+9", "Asia/Nowhere", "asia/seoul", "a".repeat(300))) {
                    assertError(updateProfile(accessToken, mapOf("timeZone" to timeZone)), ErrorCode.INVALID_INPUT)
                    assertError(updateProfile(accessToken, mapOf("nickname" to "새 이름", "timeZone" to timeZone)), ErrorCode.INVALID_INPUT)
                }
                assertError(updateProfile(accessToken, emptyMap()), ErrorCode.INVALID_INPUT)

                val user = userRepository.findAll().single()
                user.nickname shouldBe "내 이름"
                user.timeZone shouldBe null
            }

            test("시간대를 바꾼 뒤 24시간이 되기 전의 변경은 다시 바꿀 수 있는 시각과 함께 거절하고 24시간이 되면 허용한다") {
                val changedAt = Instant.parse("2026-12-20T03:00:00.123456Z")
                val nextChangeableAt = changedAt.plus(Duration.ofHours(24))
                signUpAndGetAccessToken("interval-account", "내 이름")
                clock.reset(changedAt)
                updateMyProfile(mapOf("timeZone" to "America/Los_Angeles")).status shouldBe 200

                clock.reset(nextChangeableAt.minus(1, ChronoUnit.MICROS))
                val rejected = updateMyProfile(mapOf("nickname" to "바뀐 이름", "timeZone" to "Asia/Seoul"))
                rejected.status shouldBe 409
                val body = jsonMapper.readTree(rejected.contentAsString)
                body.path("code").asString() shouldBe "TIME_ZONE_CHANGE_TOO_SOON"
                Instant.parse(body.path("data").path("nextChangeableAt").asString()) shouldBe nextChangeableAt

                // 함께 보낸 닉네임도 바꾸지 않는다.
                val user = userRepository.findAll().single()
                user.nickname shouldBe "내 이름"
                user.timeZone shouldBe ZoneId.of("America/Los_Angeles")

                clock.reset(nextChangeableAt)
                updateMyProfile(mapOf("timeZone" to "Asia/Seoul")).status shouldBe 200
                userRepository.findAll().single().timeZone shouldBe ZoneId.of("Asia/Seoul")
            }

            test("같은 시간대를 다시 보내도 성공하고 변경 간격을 다시 세지 않는다") {
                val changedAt = Instant.parse("2026-12-20T03:00:00Z")
                signUpAndGetAccessToken("resend-account", "내 이름")
                clock.reset(changedAt)
                updateMyProfile(mapOf("timeZone" to "Europe/Rome")).status shouldBe 200

                clock.advance(Duration.ofHours(23))
                updateMyProfile(mapOf("timeZone" to "Europe/Rome")).status shouldBe 200
                userRepository.findAll().single().timeZoneChangedAt shouldBe changedAt

                clock.advance(Duration.ofHours(1))
                updateMyProfile(mapOf("timeZone" to "Asia/Seoul")).status shouldBe 200
            }

            test("가입할 때 보낸 시간대와 기본 시간대를 처음 저장하는 것은 변경으로 세지 않아 바로 바꿀 수 있다") {
                val signUpRequest = signUpRequestFixture(loginRequestWithAttempt(socialId = "zoned-signup"), "가입 시간대", "Europe/Rome")
                signUp(signUpRequest).status shouldBe 201
                val zonedUser = userRepository.findAll().single()
                zonedUser.timeZone shouldBe ZoneId.of("Europe/Rome")
                zonedUser.timeZoneChangedAt shouldBe null
                updateMyProfile(mapOf("timeZone" to "America/New_York"), zonedUser.id).status shouldBe 200

                signUp(request("unzoned-signup", "시간대 없음")).status shouldBe 201
                val unzonedUserId = userRepository.findAll().single { it.id != zonedUser.id }.id
                updateMyProfile(mapOf("timeZone" to "Asia/Seoul"), unzonedUserId).status shouldBe 200
                updateMyProfile(mapOf("timeZone" to "America/New_York"), unzonedUserId).status shouldBe 200
            }

            test("닉네임이 중복되어 실패하면 함께 보낸 시간대도 저장하지 않는다") {
                signUpAndGetAccessToken("other-account", "사용 중")
                val accessToken = signUpAndGetAccessToken("rollback-account", "내 이름")

                assertError(updateProfile(accessToken, mapOf("nickname" to "사용 중", "timeZone" to "Europe/Rome")), ErrorCode.NICKNAME_TAKEN)

                val user = userRepository.findAll().single { it.nickname == "내 이름" }
                user.timeZone shouldBe null
                user.timeZoneChangedAt shouldBe null
            }

            test("서로 다른 시간대로 동시에 바꾸면 하나만 저장한다") {
                val accessToken = signUpAndGetAccessToken("concurrent-zone-account", "내 이름")

                val statuses = parallelStatuses(
                    { updateProfile(accessToken, mapOf("timeZone" to "Europe/Rome")) },
                    { updateProfile(accessToken, mapOf("timeZone" to "America/New_York")) },
                )
                statuses shouldContainExactlyInAnyOrder listOf(200, 409)

                // 200을 받은 요청의 시간대만 남고, 그 변경 시각이 다음 변경의 기준이 된다.
                val savedTimeZone = if (statuses.first() == 200) "Europe/Rome" else "America/New_York"
                val user = userRepository.findAll().single()
                user.timeZone shouldBe ZoneId.of(savedTimeZone)
                user.timeZoneChangedAt shouldNotBe null
            }
        }

        context("GET /api/v1/nicknames/suggestion") {
            test("로그인 없이 형용사, 색, 동물을 조합한 닉네임 하나를 추천하고 회원은 만들지 않는다") {
                val response = suggestion()

                response.status shouldBe 200
                val suggested = data(response)
                suggested.properties().map { it.key }.toSet() shouldBe setOf("nickname")
                suggested.path("nickname").asString() shouldMatch Regex("[가-힣]{2,4} [가-힣]{2,3} [가-힣]{1,3}")
                data(availability(suggested.path("nickname").asString())).path("available").asBoolean() shouldBe true
                userRepository.count() shouldBe 0L
            }

            test("추천한 닉네임은 예약하지 않아 다른 이름으로 가입해도 남아 있고 그 이름으로 가입하면 사용 중이 된다") {
                every { anonymousNicknameGenerator.generateCandidates() } returns listOf("다정한 수달", "다정한 수달27")
                data(suggestion()).path("nickname").asString() shouldBe "다정한 수달"
                signUpAndGetAccessToken("renamed-account", "내가 고른 이름")
                data(availability("다정한 수달")).path("available").asBoolean() shouldBe true
                data(suggestion()).path("nickname").asString() shouldBe "다정한 수달"

                val accessToken = signUpAndGetAccessToken("suggested-account", "다정한 수달")

                data(me(accessToken)).path("nickname").asString() shouldBe "다정한 수달"
                assertError(signUp(request("late-account", "다정한 수달")), ErrorCode.NICKNAME_TAKEN)
            }

            test("사용 중인 이름은 건너뛰고 숫자 없는 이름이 모두 사용 중이면 숫자를 붙인 이름을 한 번의 조회로 추천한다") {
                every { anonymousNicknameGenerator.generateCandidates() } returns
                    listOf("다정한 수달", "씩씩한 토끼", "다정한 수달27", "씩씩한 토끼99")
                signUpAndGetAccessToken("first-taken", "다정한 수달")
                data(suggestion()).path("nickname").asString() shouldBe "씩씩한 토끼"
                signUpAndGetAccessToken("second-taken", "씩씩한 토끼")
                Mockito.clearInvocations(userRepository)

                val response = suggestion()

                response.status shouldBe 200
                data(response).path("nickname").asString() shouldBe "다정한 수달27"
                Mockito.verify(userRepository).findUsedNicknameKeys(Mockito.anyCollection())
                Mockito.verifyNoMoreInteractions(userRepository)
            }

            test("후보가 모두 사용 중이면 다른 회원의 닉네임을 추천하지 않고 503으로 응답한다") {
                every { anonymousNicknameGenerator.generateCandidates() } returns listOf("다정한 수달", "다정한 수달27")
                signUpAndGetAccessToken("first-taken", "다정한 수달")
                signUpAndGetAccessToken("second-taken", "다정한 수달27")

                assertError(suggestion(), ErrorCode.SERVICE_UNAVAILABLE)
            }

            test("오래된 Access Token 헤더가 남아 있어도 닉네임을 추천한다") {
                suggestion(authorization = "Bearer not-a-jwt").status shouldBe 200
            }

            test("POST 닉네임 추천은 GET 공개 설정을 공유하지 않는다") {
                assertError(
                    mockMvc.post("/api/v1/nicknames/suggestion").andReturn().response,
                    ErrorCode.UNAUTHORIZED,
                )
            }

            test("실제 후보는 세 낱말 이름과 같은 이름에 1부터 99까지 붙인 이름이며 모두 닉네임 규칙을 통과한다") {
                val candidates = List(200) { anonymousNicknameGenerator.generateCandidates() }

                candidates.forEach { generated ->
                    val (wordNicknames, numberedNicknames) = generated.chunked(5)
                    wordNicknames.forEach { it shouldMatch Regex("[가-힣]{2,4} [가-힣]{2,3} [가-힣]{1,3}") }
                    numberedNicknames.zip(wordNicknames).forEach { (numberedNickname, wordNickname) ->
                        numberedNickname shouldMatch Regex(Regex.escape(wordNickname) + "[1-9]\\d?")
                    }
                }
                candidates.flatten().forEach { User.normalizeAndValidateNickname(it) shouldBe it }
            }
        }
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

    private fun socialRequest(
        socialId: String,
    ): LoginRequest {
        return loginRequestWithAttempt(socialId = socialId)
    }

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

    private fun updateNickname(
        accessToken: String,
        nickname: String,
    ): MockHttpServletResponse {
        return updateProfile(accessToken, mapOf("nickname" to nickname))
    }

    private fun updateProfile(
        accessToken: String,
        body: Map<String, String>,
    ): MockHttpServletResponse {
        return mockMvc.patch("/api/v1/users/me") {
            header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(body)
        }.andReturn().response
    }

    // 시계를 토큰 만료 뒤로 옮기는 테스트에서 쓴다. 회원을 지정하지 않으면 가입한 한 명으로 요청한다.
    private fun updateMyProfile(
        body: Map<String, String>,
        userId: String = userRepository.findAll().single().id,
    ): MockHttpServletResponse {
        return mockMvc.patch("/api/v1/users/me") {
            with(jwt().jwt { it.subject(userId) })
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(body)
        }.andReturn().response
    }

    private fun suggestion(
        authorization: String? = null,
    ): MockHttpServletResponse {
        return mockMvc.get("/api/v1/nicknames/suggestion") {
            if (authorization != null) {
                header(HttpHeaders.AUTHORIZATION, authorization)
            }
        }.andReturn().response
    }
}
