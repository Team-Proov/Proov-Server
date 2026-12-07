package proov.domain.auth.controller

import com.ninjasquad.springmockk.MockkBean
import com.ninjasquad.springmockk.MockkSpyBean
import io.kotest.assertions.assertSoftly
import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldHaveLength
import io.kotest.matchers.string.shouldNotBeBlank
import io.kotest.assertions.throwables.shouldThrow
import io.mockk.clearMocks
import io.mockk.every
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.RequestEntity
import org.springframework.http.ResponseEntity
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.support.TransactionSynchronizationManager
import proov.IntegrationSpec
import proov.domain.auth.dto.request.LoginRequest
import proov.domain.auth.dto.request.SignupRequest
import proov.domain.user.repository.UserRepository
import proov.domain.user.service.UserService
import proov.fixtures.OidcTokenFixture
import proov.fixtures.loginRequestFixture
import proov.fixtures.signupRequestFixture
import proov.global.exception.ErrorCode
import proov.global.auth.jwt.components.AccessTokenGenerator
import org.springframework.web.client.RestOperations
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.Date
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@ApplyExtension(SpringExtension::class)
class AuthControllerSignupTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val userRepository: UserRepository,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val userService: UserService,
) : IntegrationSpec() {
    @field:MockkBean(name = "oidcRestOperations")
    private lateinit var restOperations: RestOperations

    @field:MockkSpyBean
    private lateinit var accessTokenGenerator: AccessTokenGenerator

    private val tokens = OidcTokenFixture()

    init {
        beforeTest {
            userRepository.deleteAllInBatch()
            clearMocks(restOperations)
            clearMocks(accessTokenGenerator)
            every { restOperations.exchange(any<RequestEntity<*>>(), String::class.java) } answers {
                TransactionSynchronizationManager.isActualTransactionActive() shouldBe false
                ResponseEntity.ok(tokens.publicKeys)
            }
        }

        context("소셜 로그인에서 회원가입으로 이동") {
            test("신규 계정에는 미가입 여부만 반환하고 회원이나 가입 토큰을 만들지 않는다") {
                val response = login(socialRequest("pending-account"))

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
                register("known-account", "수달")

                val response = login(socialRequest("known-account"))

                response.status shouldBe 200
                data(response).path("isCompletedSignUp").asBoolean() shouldBe true
                data(response).path("tokens").path("accessToken").asString().shouldNotBeBlank()
            }

            test("앱은 로그인에 사용한 소셜 ID 토큰을 닉네임과 함께 다시 제출한다") {
                val loginRequest = socialRequest("same-social-token")
                login(loginRequest).status shouldBe 200

                val response = signup(signupRequestFixture(loginRequest, "성실한 수달"))
                val profile = data(me(data(response).path("accessToken").asString()))

                response.status shouldBe 201
                profile.path("id").asString().shouldHaveLength(13)
                profile.path("nickname").asString() shouldBe "성실한 수달"
            }
        }

        context("POST /api/v1/auth/signup") {
            test("INSERT 이후 토큰 발급이 실패하면 회원 저장도 롤백한다") {
                every { accessTokenGenerator.generate(any()) } throws IllegalStateException("test token generation failure")

                signup(request("token-failure-account")).status shouldBe 500
                userRepository.count() shouldBe 0L
            }

            test("로그인 API를 거치지 않아도 유효한 소셜 토큰을 서버에서 검증하고 가입한다") {
                signup(request("direct-signup")).status shouldBe 201
                userRepository.count() shouldBe 1L
            }

            test("오래된 Access Token 헤더가 남아 있어도 본문의 소셜 토큰으로 가입한다") {
                signup(request("stale-bearer"), "Bearer not-a-jwt").status shouldBe 201
            }

            test("소셜 ID만 보내고 ID 토큰을 생략하면 거절한다") {
                assertError(signup(mapOf("provider" to "KAKAO", "socialId" to "victim", "nickname" to "수달")), ErrorCode.INVALID_INPUT)
            }

            test("유효하지 않은 소셜 제공자는 입력 오류로 거절한다") {
                assertError(signup(mapOf("provider" to "NAVER", "idToken" to "x", "nickname" to "수달")), ErrorCode.INVALID_INPUT)
            }

            test("서명이 다른 소셜 ID 토큰은 거절한다") {
                assertError(signup(requestWithToken(tokens.invalidSignatureToken())), ErrorCode.INVALID_ID_TOKEN)
                userRepository.count() shouldBe 0L
            }

            test("JWT가 아닌 문자열은 거절한다") {
                assertError(signup(requestWithToken("not-an-id-token")), ErrorCode.INVALID_ID_TOKEN)
            }

            test("만료된 소셜 ID 토큰으로 가입할 수 없다") {
                val token = tokens.idToken { expirationTime(Date.from(Instant.now().minusSeconds(3600))) }

                assertError(signup(requestWithToken(token)), ErrorCode.INVALID_ID_TOKEN)
            }

            test("다른 앱의 소셜 ID 토큰은 거절한다") {
                assertError(signup(requestWithToken(tokens.idToken { audience("another-client") })), ErrorCode.INVALID_ID_TOKEN)
            }

            test("소셜 제공자와 토큰 발급자가 다르면 거절한다") {
                assertError(signup(requestWithToken(tokens.idToken { issuer("https://other.example") })), ErrorCode.INVALID_ID_TOKEN)
            }

            test("우리 Access Token은 소셜 ID 토큰으로 사용할 수 없다") {
                assertError(signup(requestWithToken(register("existing-account", "기존 회원"))), ErrorCode.INVALID_ID_TOKEN)
            }

            test("닉네임 오류 후 같은 소셜 인증 정보로 수정해 다시 제출할 수 있다") {
                val loginRequest = socialRequest("retry-account")

                assertError(signup(signupRequestFixture(loginRequest, "가".repeat(16))), ErrorCode.NICKNAME_LENGTH)
                signup(signupRequestFixture(loginRequest, "다시 시도")).status shouldBe 201
            }

            test("같은 소셜 계정으로 두 회원을 만들 수 없다") {
                register("duplicate-account", "첫 회원")

                assertError(signup(request("duplicate-account", "다른 회원")), ErrorCode.ALREADY_SIGNED_UP)
                userRepository.count() shouldBe 1L
            }

            test("같은 계정의 동시 가입은 한 회원만 만든다") {
                val first = request("concurrent-account", "첫 닉네임")
                val second = request("concurrent-account", "둘째 닉네임")

                parallel({ signup(first) }, { signup(second) }).shouldContainExactlyInAnyOrder(201, 409)
                userRepository.count() shouldBe 1L
            }

            test("서로 다른 계정이 같은 닉네임으로 동시에 가입하면 한 명만 저장한다") {
                val first = request("first-account", "같은 이름")
                val second = request("second-account", "같은 이름")

                parallel({ signup(first) }, { signup(second) }).shouldContainExactlyInAnyOrder(201, 409)
                userRepository.count() shouldBe 1L
            }

            test("특수문자는 허용하고 저장한다") {
                register("special-account", "가은_!@#*+")
                userRepository.findAll().single().nickname shouldBe "가은_!@#*+"
            }

            test("앞뒤 공백은 제거하고 중간 연속 공백은 하나로 바꾼다") {
                register("space-account", "   가     은   ")
                userRepository.findAll().single().nickname shouldBe "가 은"
            }

            test("공백 정리 이후의 값으로 15자 제한을 검사한다") {
                register("length-account", "  " + "가".repeat(15) + "  ")
                userRepository.findAll().single().nickname shouldBe "가".repeat(15)
            }

            test("분해된 한글은 NFC로 합친 뒤 15자를 검사한다") {
                register("decomposed-account", "\u1100\u1161\u11A8".repeat(15))
                userRepository.findAll().single().nickname shouldBe "각".repeat(15)
            }

            test("원문 100자는 정리 후 저장하고 101자는 정리 전에 거절한다") {
                register("raw-limit-account", " ".repeat(99) + "가")
                assertError(signup(request("raw-over-limit-account", " ".repeat(100) + "나")), ErrorCode.INVALID_INPUT)
                userRepository.count() shouldBe 1L
            }

            test("정리 후 16자인 닉네임은 길이 오류로 거절한다") {
                assertError(signup(request("normalized-over-limit", "가".repeat(16))), ErrorCode.NICKNAME_LENGTH)
            }

            listOf("♥", "©", "™", "☀", "✔", "♡", "☆").forEach { symbol ->
                test("텍스트 기호 $symbol 은 가입과 사용 가능 여부 조회에서 허용한다") {
                    data(availability(symbol)).path("available").asBoolean() shouldBe true
                    register("text-symbol-account", symbol)
                    data(availability(symbol)).path("available").asBoolean() shouldBe false
                }
            }

            test("공백만 입력한 닉네임은 미입력으로 거절한다") {
                assertError(signup(request("blank-account", "   ")), ErrorCode.INVALID_INPUT)
            }

            listOf("가은😀", "가은1️⃣", "가은1\u20E3", "가은💗", "가은🇰🇷").forEach { nickname ->
                test("이모지 닉네임 $nickname 거절") {
                    assertError(signup(request("emoji-account", nickname)), ErrorCode.NICKNAME_EMOJI_NOT_ALLOWED)
                }
            }

            test("눈에 보이지 않는 제어 문자만으로 가입할 수 없다") {
                assertError(signup(request("invisible-account", "\u200B")), ErrorCode.NICKNAME_INVALID_CHAR)
            }

            listOf(0x034F, 0x115F, 0x1160, 0x17B4, 0x17B5, 0x180B, 0x180D, 0x180E, 0x180F, 0x200B, 0x2800, 0x3164, 0xFE00, 0xFE0F, 0xFFA0, 0xE0100, 0xE01EF).forEach { codePoint ->
                test("U+${codePoint.toString(16).uppercase()} 단독 입력과 기존 닉네임 뒤에 붙이는 우회를 두 API 모두 거절한다") {
                    register("visible-account", "민경")
                    val invisible = String(Character.toChars(codePoint))

                    listOf(invisible, "민경" + invisible).forEach { nickname ->
                        assertError(signup(request("invisible-account", nickname)), ErrorCode.NICKNAME_INVALID_CHAR)
                        assertError(availability(nickname), ErrorCode.NICKNAME_INVALID_CHAR)
                    }
                    userRepository.count() shouldBe 1L
                }
            }

            test("텍스트 기호를 이모지로 바꾸는 선택자도 거절한다") {
                assertError(signup(request("emoji-selector", "♥\uFE0F")), ErrorCode.NICKNAME_INVALID_CHAR)
                assertError(availability("♥\uFE0F"), ErrorCode.NICKNAME_INVALID_CHAR)
            }

            test("정규화한 닉네임이 중복되면 수정 후 다시 제출할 수 있다") {
                register("first-account", "ＦＯＯ")
                val loginRequest = socialRequest("second-account")

                assertError(signup(signupRequestFixture(loginRequest, "foo")), ErrorCode.NICKNAME_TAKEN)
                signup(signupRequestFixture(loginRequest, "다른 이름")).status shouldBe 201
            }
        }

        context("GET /api/v1/nicknames/availability") {
            test("가입과 동일한 공백 처리 후 중복을 확인한다") {
                register("known-account", "가 은")
                data(availability("  가     은  ")).path("available").asBoolean() shouldBe false
            }

            test("별도로 요청되지 않은 금칙어 정책은 적용하지 않는다") {
                data(availability("admin")).path("available").asBoolean() shouldBe true
            }

            test("중복 확인에서도 이모지는 거절한다") {
                assertError(availability("가은😀"), ErrorCode.NICKNAME_EMOJI_NOT_ALLOWED)
            }

            test("중복 확인에서도 공백만 입력하면 거절한다") {
                assertError(availability("   "), ErrorCode.INVALID_INPUT)
            }

            test("중복 확인의 과도하게 긴 입력은 거절한다") {
                assertError(availability("가".repeat(1000)), ErrorCode.INVALID_INPUT)
            }

            test("중복 확인도 원문 100자와 정리 후 15자 제한을 구분한다") {
                data(availability(" ".repeat(99) + "가")).path("available").asBoolean() shouldBe true
                assertError(availability(" ".repeat(100) + "가"), ErrorCode.INVALID_INPUT)
                assertError(availability("가".repeat(16)), ErrorCode.NICKNAME_LENGTH)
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
                val response = mockMvc.post("/proov/api/v1/auth/signup") {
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

            listOf("/api/v1/auth/login", "/api/v1/auth/signup").forEach { path ->
                test("GET $path 는 POST 공개 설정을 공유하지 않는다") {
                    assertError(mockMvc.get(path).andReturn().response, ErrorCode.UNAUTHORIZED)
                }
            }

            test("POST 닉네임 조회는 GET 공개 설정을 공유하지 않는다") {
                assertError(mockMvc.post("/api/v1/nicknames/availability").andReturn().response, ErrorCode.UNAUTHORIZED)
            }

            test("context path가 있는 프로필 조회도 인증 없이 접근할 수 없다") {
                assertError(mockMvc.get("/proov/api/v1/users/me") { contextPath = "/proov" }.andReturn().response, ErrorCode.UNAUTHORIZED)
            }
        }

        test("내 프로필 조회는 Access Token 없이 호출할 수 없다") {
            assertError(mockMvc.get("/api/v1/users/me").andReturn().response, ErrorCode.UNAUTHORIZED)
        }
    }

    private fun socialRequest(
        socialId: String,
    ): LoginRequest {
        return loginRequestFixture(tokens.idToken(socialId = socialId))
    }

    private fun request(
        socialId: String,
        nickname: String = "성실한 수달",
    ): SignupRequest {
        return signupRequestFixture(socialRequest(socialId), nickname)
    }

    private fun requestWithToken(
        idToken: String,
    ): SignupRequest {
        return signupRequestFixture(loginRequestFixture(idToken))
    }

    private fun login(
        request: LoginRequest,
    ): MockHttpServletResponse {
        return mockMvc.post("/api/v1/auth/login") {
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(request)
        }.andReturn().response
    }

    private fun signup(
        request: Any,
        authorization: String? = null,
    ): MockHttpServletResponse {
        return mockMvc.post("/api/v1/auth/signup") {
            authorization?.let { header(HttpHeaders.AUTHORIZATION, it) }
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(request)
        }.andReturn().response
    }

    private fun register(
        socialId: String,
        nickname: String,
    ): String {
        val response = signup(request(socialId, nickname))
        response.status shouldBe 201

        return data(response).path("accessToken").asString()
    }

    private fun me(
        accessToken: String,
    ): MockHttpServletResponse {
        return mockMvc.get("/api/v1/users/me") { header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken) }.andReturn().response
    }

    private fun availability(
        nickname: String,
    ): MockHttpServletResponse {
        return mockMvc.get("/api/v1/nicknames/availability") { param("value", nickname) }.andReturn().response
    }

    private fun data(
        response: MockHttpServletResponse,
    ): JsonNode {
        return jsonMapper.readTree(response.contentAsString).path("data")
    }

    private fun assertError(
        response: MockHttpServletResponse,
        errorCode: ErrorCode,
    ) {
        response.status shouldBe errorCode.status.value()
        jsonMapper.readTree(response.contentAsString).path("code").asString() shouldBe errorCode.name
    }

    private fun parallel(
        first: () -> MockHttpServletResponse,
        second: () -> MockHttpServletResponse,
    ): List<Int> {
        val executor = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        try {
            val tasks = listOf(first, second).map { operation -> executor.submit(Callable { start.await(); operation().status }) }
            start.countDown()

            return tasks.map { it.get(15, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }
}
