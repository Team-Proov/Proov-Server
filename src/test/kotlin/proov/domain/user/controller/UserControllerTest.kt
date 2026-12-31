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
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldNotBeBlank
import io.mockk.clearMocks
import io.mockk.every
import jakarta.persistence.EntityManager
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.URI
import java.sql.SQLException
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.Date
import javax.imageio.ImageIO
import org.hibernate.exception.ConstraintViolationException
import org.mockito.Mockito
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.reset
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.http.RequestEntity
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.client.RestOperations
import proov.common.IntegrationSpec
import proov.common.countStatements
import proov.config.AdjustableClock
import proov.config.AdjustableClockConfig
import proov.config.FakeS3Client
import proov.config.FakeS3Config
import proov.domain.auth.dto.request.LoginRequest
import proov.domain.auth.repository.RefreshTokenRepository
import proov.domain.s3.entity.Image
import proov.domain.s3.enums.ImageTargetType
import proov.domain.user.component.AnonymousNicknameGenerator
import proov.domain.user.dto.request.SignUpRequest
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.domain.user.repository.UserRepository
import proov.domain.user.service.UserService
import proov.fixtures.DatabaseFixture
import proov.fixtures.loginRequestFixture
import proov.fixtures.OidcTokenFixture
import proov.fixtures.signUpRequestFixture
import proov.fixtures.UNISSUED_LOGIN_TOKEN
import proov.global.auth.jwt.components.AccessTokenGenerator
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.JsonNode

@ApplyExtension(SpringExtension::class)
@Import(AdjustableClockConfig::class, FakeS3Config::class)
@TestPropertySource(properties = ["proov.s3.bucket=proov-test-images"])
class UserControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val refreshTokenRepository: RefreshTokenRepository,
    @Autowired private val userService: UserService,
    @Autowired private val clock: AdjustableClock,
    @Autowired private val transaction: TransactionTemplate,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val database: JdbcTemplate,
    @Autowired private val fakeS3: FakeS3Client,
) : IntegrationSpec() {
    private val fixture = DatabaseFixture(transaction, entityManager, clock)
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
            fakeS3.reset()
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

        context("회원가입용 프로필 사진") {
            test("가입 전에 발급받은 주소에 사진을 올리면 가입과 동시에 회원 소유의 프로필 사진이 된다") {
                val login = socialRequest("profile-signup")
                val imageId = uploadSignUpImage(login)
                statusOf(imageId) shouldBe "PENDING"
                targetOf(imageId) shouldBe null
                userRepository.count() shouldBe 0L

                val result = signUp(signUpRequestFixture(login, imageId = imageId))
                result.status shouldBe 201
                val profile = data(me(data(result).path("accessToken").asString()))
                val userId = profile.path("id").asString()
                val profileImage = profile.path("profileImage")
                profileImage.path("imageId").asString() shouldBe imageId
                URI(profileImage.path("url").asString()).path.endsWith("/images/signup/$imageId.png") shouldBe true
                statusOf(imageId) shouldBe "UPLOADED"
                targetOf(imageId) shouldBe "PROFILE:$userId"
                database.queryForObject("select uploader_user_id from images where id = ?", String::class.java, imageId) shouldBe userId

                // 가입에 쓴 시도는 재사용할 수 없고, 가입한 뒤에는 기존 프로필 수정 계약을 그대로 쓴다.
                assertError(issueSignUpUpload(login), ErrorCode.LOGIN_ATTEMPT_INVALID)
                callMyProfile(HttpMethod.PATCH, userId, mapOf("imageId" to imageId)).status shouldBe 200
                callMyProfile(HttpMethod.PATCH, userId, mapOf("resetImage" to true)).status shouldBe 200
                statusOf(imageId) shouldBe "DISCARDED"
            }

            test("로그인 시도와 소셜 서명이 유효한 미가입 계정에만 주소를 발급한다") {
                assertError(issueSignUpUpload(loginRequestFixture("invalid")), ErrorCode.LOGIN_ATTEMPT_INVALID)
                assertError(issueSignUpUpload(loginRequestWithAttempt(idToken = "invalid")), ErrorCode.INVALID_ID_TOKEN)
                val wrongNonce = loginRequestWithAttempt { claim("nonce", "another-nonce") }
                assertError(issueSignUpUpload(wrongNonce), ErrorCode.INVALID_ID_TOKEN)

                signUpAndGetAccessToken("registered-photo", "기존 회원")
                assertError(issueSignUpUpload(socialRequest("registered-photo")), ErrorCode.ALREADY_SIGNED_UP)
                val expired = socialRequest("expired-photo")
                clock.advance(Duration.ofMinutes(5))
                assertError(issueSignUpUpload(expired), ErrorCode.LOGIN_ATTEMPT_INVALID)
                database.queryForObject("select count(*) from images", Long::class.java) shouldBe 0L
            }

            test("10MB까지 주소를 발급하고 용량 초과와 지원하지 않는 형식은 거절한다") {
                val login = socialRequest("signup-limits")

                // 형식과 크기를 먼저 검사해 사용할 수 없는 파일에는 로그인 시도 조회와 업로드 예약을 하지 않는다.
                entityManager.countStatements {
                    assertError(issueSignUpUpload(login, 0), ErrorCode.INVALID_INPUT)
                    assertError(issueSignUpUpload(login, 10_000_001), ErrorCode.IMAGE_SIZE_EXCEEDED)
                    assertError(issueSignUpUpload(login, 100, "image/gif"), ErrorCode.IMAGE_TYPE_NOT_SUPPORTED)
                    assertError(issueSignUpUpload(login, 10_000_001, "image/gif"), ErrorCode.IMAGE_TYPE_NOT_SUPPORTED)
                } shouldBe 0L

                val response = issueSignUpUpload(login, 10_000_000)
                response.status shouldBe 201
                val headers = data(response).path("uploadHeaders")
                headers.path("Content-Type").asString() shouldBe "image/png"
                headers.path("Content-Length").asString() shouldBe "10000000"
                headers.path("If-None-Match").asString() shouldBe "*"
            }

            test("같은 시도의 다른 계정과 같은 계정의 다른 시도는 사진을 가져갈 수 없다") {
                val attempt = startLogin()
                val loginToken = attempt.path("loginToken").asString()
                val nonce = attempt.path("nonce").asString()
                val firstToken = tokens.idToken(socialId = "first") { claim("nonce", nonce) }
                val secondToken = tokens.idToken(socialId = "second") { claim("nonce", nonce) }
                val owner = loginRequestFixture(firstToken, loginToken = loginToken)
                val otherAccount = loginRequestFixture(secondToken, loginToken = loginToken)
                val imageId = uploadSignUpImage(owner)

                // 저장소가 응답하지 않아도 소유권이 다르면 내용을 다운로드하기 전에 거절한다.
                fakeS3.unavailable = true
                for (other in listOf(otherAccount, socialRequest("first"))) {
                    assertError(signUp(signUpRequestFixture(other, imageId = imageId)), ErrorCode.IMAGE_NOT_FOUND)
                }
                userRepository.count() shouldBe 0L
                fakeS3.unavailable = false
                signUp(signUpRequestFixture(owner, imageId = imageId)).status shouldBe 201
            }

            test("회원용 사진을 가입에 쓰거나 미가입 사진을 기존 회원의 프로필에 쓸 수 없다") {
                val memberId = fixture.saveUser()
                val memberImageId = fixture.saveImage(memberId)
                val login = socialRequest("signup-separate")
                val imageId = uploadSignUpImage(login)

                assertError(signUp(signUpRequestFixture(login, imageId = memberImageId)), ErrorCode.IMAGE_NOT_FOUND)
                assertError(callMyProfile(HttpMethod.PATCH, memberId, mapOf("imageId" to imageId)), ErrorCode.IMAGE_NOT_FOUND)
                targetOf(memberImageId) shouldBe null
                targetOf(imageId) shouldBe null
            }

            test("미업로드, 실물 불일치, 저장소 장애로 실패해도 같은 시도로 정상 사진을 보내 가입할 수 있다") {
                val login = socialRequest("signup-invalid")
                val pendingId = data(issueSignUpUpload(login)).path("imageId").asString()
                assertError(signUp(signUpRequestFixture(login, imageId = pendingId)), ErrorCode.IMAGE_NOT_UPLOADED)
                val invalidId = uploadSignUpImage(login, "not-an-image".toByteArray())
                assertError(signUp(signUpRequestFixture(login, imageId = invalidId)), ErrorCode.IMAGE_TYPE_NOT_SUPPORTED)

                val validId = uploadSignUpImage(login)
                val request = signUpRequestFixture(login, imageId = validId)
                fakeS3.unavailable = true
                assertError(signUp(request), ErrorCode.IMAGE_STORAGE_UNAVAILABLE)
                userRepository.count() shouldBe 0L
                fakeS3.unavailable = false
                signUp(request).status shouldBe 201
            }

            test("토큰 발급에서 실패하면 사진 귀속과 회원 생성이 모두 되돌아가 같은 사진으로 재시도할 수 있다") {
                val login = socialRequest("signup-rollback")
                val imageId = uploadSignUpImage(login)
                val request = signUpRequestFixture(login, imageId = imageId)
                every { accessTokenGenerator.generate(any(), any(), any()) } throws IllegalStateException("Token signing failed")

                assertError(signUp(request), ErrorCode.INTERNAL_SERVER_ERROR)
                statusOf(imageId) shouldBe "PENDING"
                targetOf(imageId) shouldBe null
                userRepository.count() shouldBe 0L
                refreshTokenRepository.count() shouldBe 0L
                clearMocks(accessTokenGenerator)
                signUp(request).status shouldBe 201
            }

            test("같은 시도와 같은 사진으로 동시에 제출해도 한 회원과 한 세션만 만든다") {
                val login = socialRequest("signup-parallel")
                val imageId = uploadSignUpImage(login)
                val request = signUpRequestFixture(login, imageId = imageId)

                val statuses = parallelStatuses({ signUp(request) }, { signUp(request) })
                statuses.count { it == 201 } shouldBe 1
                // 먼저 커밋된 시점에 따라 이미 사용한 로그인 시도 또는 이미 귀속된 사진으로 거절한다.
                (statuses.single { it != 201 } in setOf(401, 404)) shouldBe true
                val user = userRepository.findAll().single()
                targetOf(imageId) shouldBe "PROFILE:${user.id}"
                refreshTokenRepository.count() shouldBe 1L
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
            shouldThrow<CustomException> {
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
                profile.properties().map { it.key }.toSet() shouldBe setOf("id", "nickname", "profileImage")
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

            test("닉네임 수정은 기존 시간대를 변경하지 않으며 시간대만 보내는 요청은 거절한다") {
                val accessToken = signUpAndGetAccessToken("zoned-account", "내 이름")
                val user = userRepository.findAll().single()
                user.updateTimeZone(ZoneId.of("America/New_York"))
                userRepository.saveAndFlush(user)

                updateNickname(accessToken, "바뀐 이름").status shouldBe 200
                userRepository.findAll().single().timeZone shouldBe ZoneId.of("America/New_York")
                assertError(
                    mockMvc.patch("/api/v1/users/me") {
                        header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                        contentType = MediaType.APPLICATION_JSON
                        content = jsonMapper.writeValueAsString(mapOf("timeZone" to "Europe/Rome"))
                    }.andReturn().response,
                    ErrorCode.INVALID_INPUT,
                )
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

        // 프로필 사진은 가입 절차 없이 저장한 회원과 사진 기록으로 요청하고, 회원 ID를 JWT subject로 넣는다.
        context("프로필 사진") {
            context("GET /api/v1/users/me") {
                test("프로필 사진을 설정하지 않았으면 profileImage를 null로 반환한다") {
                    val userId = fixture.saveUser()

                    val profile = data(callMyProfile(HttpMethod.GET, userId))

                    profile.properties().map { it.key }.toSet() shouldBe setOf("id", "nickname", "profileImage")
                    profile.path("id").asString() shouldBe userId
                    profile.path("profileImage").isNull shouldBe true
                }

                test("내 프로필 사진의 ID와 조회 주소를 반환하고 다른 회원의 사진은 섞지 않는다") {
                    val userId = fixture.saveUser()
                    val otherUserId = fixture.saveUser()
                    val imageId = fixture.saveImage(userId)
                    val otherImageId = fixture.saveImage(otherUserId)
                    callMyProfile(HttpMethod.PATCH, userId, mapOf("imageId" to imageId)).status shouldBe 200
                    callMyProfile(HttpMethod.PATCH, otherUserId, mapOf("imageId" to otherImageId)).status shouldBe 200

                    val profileImage = data(callMyProfile(HttpMethod.GET, userId)).path("profileImage")

                    profileImage.properties().map { it.key }.toSet() shouldBe setOf("imageId", "url")
                    profileImage.path("imageId").asString() shouldBe imageId
                    URI.create(profileImage.path("url").asString()).path shouldBe "/images/$userId/$imageId.jpg"
                    data(callMyProfile(HttpMethod.GET, otherUserId)).path("profileImage").path("imageId").asString() shouldBe otherImageId
                }
            }

            context("PATCH /api/v1/users/me") {
                test("사진만 보내면 닉네임은 그대로 두고 프로필 사진을 연결해 변경 뒤 프로필을 반환한다") {
                    val userId = fixture.saveUser()
                    val nickname = nicknameOf(userId)
                    val imageId = fixture.saveImage(userId)

                    val response = callMyProfile(HttpMethod.PATCH, userId, mapOf("imageId" to imageId))

                    response.status shouldBe 200
                    data(response).path("nickname").asString() shouldBe nickname
                    data(response).path("profileImage").path("imageId").asString() shouldBe imageId
                    targetOf(imageId) shouldBe "PROFILE:$userId"
                }

                test("사진을 교체하거나 기본 이미지로 되돌린 뒤 응답을 위해 사진을 다시 조회하지 않는다") {
                    val userId = fixture.saveUser()
                    val imageId = fixture.saveImage(userId)

                    // 회원과 사진 잠금, 새 사진 연결 UPDATE, 이전 사진 조회가 한 번씩 실행된다.
                    entityManager.countStatements {
                        val response = callMyProfile(HttpMethod.PATCH, userId, mapOf("imageId" to imageId))
                        response.status shouldBe 200
                        val image = data(response).path("profileImage")
                        image.path("imageId").asString() shouldBe imageId
                        URI.create(image.path("url").asString()).path shouldBe "/images/$userId/$imageId.jpg"
                    } shouldBe 4L

                    // 회원 잠금, 현재 사진 조회와 분리 UPDATE만 실행한다.
                    entityManager.countStatements {
                        val response = callMyProfile(HttpMethod.PATCH, userId, mapOf("resetImage" to true))
                        response.status shouldBe 200
                        data(response).path("profileImage").isNull shouldBe true
                    } shouldBe 3L
                }

                test("닉네임과 사진을 함께 보내면 한 번에 바꾼다") {
                    val userId = fixture.saveUser()
                    val imageId = fixture.saveImage(userId)

                    val response = callMyProfile(HttpMethod.PATCH, userId, mapOf("nickname" to "  새   이름 ", "imageId" to imageId))

                    response.status shouldBe 200
                    data(response).path("nickname").asString() shouldBe "새 이름"
                    data(response).path("profileImage").path("imageId").asString() shouldBe imageId
                    data(callMyProfile(HttpMethod.GET, userId)).path("nickname").asString() shouldBe "새 이름"
                }

                test("닉네임만 보내면 프로필 사진은 그대로 둔다") {
                    val userId = fixture.saveUser()
                    val imageId = fixture.saveImage(userId)
                    callMyProfile(HttpMethod.PATCH, userId, mapOf("imageId" to imageId)).status shouldBe 200

                    val response = callMyProfile(HttpMethod.PATCH, userId, mapOf("nickname" to "새 이름"))

                    response.status shouldBe 200
                    data(response).path("nickname").asString() shouldBe "새 이름"
                    data(response).path("profileImage").path("imageId").asString() shouldBe imageId
                }

                test("새 사진으로 바꾸면 이전 사진은 정리 대상이 되고 같은 사진을 다시 보내도 성공한다") {
                    val userId = fixture.saveUser()
                    val previousImageId = fixture.saveImage(userId)
                    val newImageId = fixture.saveImage(userId)
                    callMyProfile(HttpMethod.PATCH, userId, mapOf("imageId" to previousImageId)).status shouldBe 200

                    callMyProfile(HttpMethod.PATCH, userId, mapOf("imageId" to newImageId)).status shouldBe 200
                    val response = callMyProfile(HttpMethod.PATCH, userId, mapOf("imageId" to newImageId))

                    response.status shouldBe 200
                    data(response).path("profileImage").path("imageId").asString() shouldBe newImageId
                    statusOf(previousImageId) shouldBe "DISCARDED"
                    statusOf(newImageId) shouldBe "UPLOADED"
                }

                test("교체로 정리 대상이 된 이전 사진을 다시 보내면 404로 거절하고 현재 사진을 유지한다") {
                    val userId = fixture.saveUser()
                    val previousImageId = fixture.saveImage(userId)
                    val currentImageId = fixture.saveImage(userId)
                    callMyProfile(HttpMethod.PATCH, userId, mapOf("imageId" to previousImageId)).status shouldBe 200
                    callMyProfile(HttpMethod.PATCH, userId, mapOf("imageId" to currentImageId)).status shouldBe 200

                    val response = callMyProfile(HttpMethod.PATCH, userId, mapOf("imageId" to previousImageId))

                    assertError(response, ErrorCode.IMAGE_NOT_FOUND)
                    statusOf(previousImageId) shouldBe "DISCARDED"
                    targetOf(previousImageId) shouldBe null
                    data(callMyProfile(HttpMethod.GET, userId)).path("profileImage").path("imageId").asString() shouldBe currentImageId
                }

                test("발급 후 24시간이 지나도록 연결하지 않은 사진은 그 시각부터 404로 거절하고 닉네임도 바꾸지 않는다") {
                    // DB가 마이크로초로 저장하므로 경계 시각이 반올림되지 않게 마이크로초 단위 시각에서 시작한다.
                    clock.reset(Instant.parse("2026-12-12T03:00:00Z"))
                    val userId = fixture.saveUser()
                    val nickname = nicknameOf(userId)
                    val usableImageId = fixture.saveImage(userId)
                    val expiredImageId = fixture.saveImage(userId)

                    clock.advance(Image.UNATTACHED_RETENTION.minus(Duration.ofNanos(1_000)))
                    callMyProfile(HttpMethod.PATCH, userId, mapOf("imageId" to usableImageId)).status shouldBe 200
                    clock.advance(Duration.ofNanos(1_000))
                    val response = callMyProfile(HttpMethod.PATCH, userId, mapOf("nickname" to "바뀌면 안 됨", "imageId" to expiredImageId))

                    assertError(response, ErrorCode.IMAGE_NOT_FOUND)
                    nicknameOf(userId) shouldBe nickname
                    targetOf(expiredImageId) shouldBe null
                    data(callMyProfile(HttpMethod.GET, userId)).path("profileImage").path("imageId").asString() shouldBe usableImageId
                }

                test("resetImage가 true면 기본 이미지로 되돌리고 사진이 없는 회원이 다시 요청해도 성공한다") {
                    val userId = fixture.saveUser()
                    val imageId = fixture.saveImage(userId)
                    callMyProfile(HttpMethod.PATCH, userId, mapOf("imageId" to imageId)).status shouldBe 200

                    val response = callMyProfile(HttpMethod.PATCH, userId, mapOf("resetImage" to true))

                    response.status shouldBe 200
                    data(response).path("profileImage").isNull shouldBe true
                    statusOf(imageId) shouldBe "DISCARDED"
                    callMyProfile(HttpMethod.PATCH, userId, mapOf("resetImage" to true)).status shouldBe 200
                    data(callMyProfile(HttpMethod.GET, userId)).path("profileImage").isNull shouldBe true
                }

                test("닉네임과 resetImage를 함께 보내면 닉네임을 바꾸고 기본 이미지로 되돌린다") {
                    val userId = fixture.saveUser()
                    val imageId = fixture.saveImage(userId)
                    callMyProfile(HttpMethod.PATCH, userId, mapOf("imageId" to imageId)).status shouldBe 200

                    val response = callMyProfile(HttpMethod.PATCH, userId, mapOf("nickname" to "새 이름", "resetImage" to true))

                    response.status shouldBe 200
                    data(response).path("nickname").asString() shouldBe "새 이름"
                    data(response).path("profileImage").isNull shouldBe true
                    statusOf(imageId) shouldBe "DISCARDED"
                    val profile = data(callMyProfile(HttpMethod.GET, userId))
                    profile.path("nickname").asString() shouldBe "새 이름"
                    profile.path("profileImage").isNull shouldBe true
                }

                test("사진 교체와 기본 이미지 복귀를 함께 보내거나 바꿀 항목이 없으면 400으로 거절한다") {
                    val userId = fixture.saveUser()
                    val imageId = fixture.saveImage(userId)
                    val invalidBodies = listOf(
                        mapOf("imageId" to imageId, "resetImage" to true),
                        emptyMap<String, Any>(),
                        mapOf("resetImage" to false),
                        mapOf("nickname" to null, "imageId" to null),
                    )

                    for (body in invalidBodies) {
                        assertError(callMyProfile(HttpMethod.PATCH, userId, body), ErrorCode.INVALID_INPUT)
                    }
                    targetOf(imageId) shouldBe null
                }

                test("쓸 수 없는 사진이면 사진 서비스의 오류로 거절하고 함께 보낸 닉네임도 바꾸지 않는다") {
                    val userId = fixture.saveUser()
                    val otherUserId = fixture.saveUser()
                    val nickname = nicknameOf(userId)
                    val otherUserImageId = fixture.saveImage(otherUserId)
                    val pendingImageId = fixture.saveImage(userId, uploaded = false)
                    val attachedImageId = fixture.saveImage(userId)
                    transaction.executeWithoutResult {
                        entityManager.find(Image::class.java, attachedImageId).attachTo(ImageTargetType.VERIFICATION, "0000000000011")
                    }
                    val rejections = linkedMapOf(
                        "not-tsid" to ErrorCode.IMAGE_NOT_FOUND,
                        otherUserImageId to ErrorCode.IMAGE_NOT_FOUND,
                        pendingImageId to ErrorCode.IMAGE_NOT_UPLOADED,
                        attachedImageId to ErrorCode.IMAGE_ALREADY_ATTACHED,
                    )

                    rejections.forEach { (imageId, errorCode) ->
                        val body = mapOf("nickname" to "바뀌면 안 됨", "imageId" to imageId)
                        assertError(callMyProfile(HttpMethod.PATCH, userId, body), errorCode)
                    }
                    nicknameOf(userId) shouldBe nickname
                    data(callMyProfile(HttpMethod.GET, userId)).path("profileImage").isNull shouldBe true
                    targetOf(otherUserImageId) shouldBe null
                }

                test("닉네임이 중복이면 함께 보낸 사진도 연결하지 않고 기존 프로필 사진을 유지한다") {
                    val userId = fixture.saveUser()
                    val otherUserId = fixture.saveUser()
                    val currentImageId = fixture.saveImage(userId)
                    val newImageId = fixture.saveImage(userId)
                    callMyProfile(HttpMethod.PATCH, userId, mapOf("imageId" to currentImageId)).status shouldBe 200

                    val response = callMyProfile(HttpMethod.PATCH, userId, mapOf("nickname" to nicknameOf(otherUserId), "imageId" to newImageId))

                    assertError(response, ErrorCode.NICKNAME_TAKEN)
                    targetOf(newImageId) shouldBe null
                    statusOf(currentImageId) shouldBe "UPLOADED"
                    data(callMyProfile(HttpMethod.GET, userId)).path("profileImage").path("imageId").asString() shouldBe currentImageId
                }

                test("같은 회원이 서로 다른 사진으로 동시에 바꿔도 프로필 사진은 한 장만 남는다") {
                    val userId = fixture.saveUser()
                    val imageIds = listOf(fixture.saveImage(userId), fixture.saveImage(userId))

                    parallelStatuses(
                        { callMyProfile(HttpMethod.PATCH, userId, mapOf("imageId" to imageIds[0])) },
                        { callMyProfile(HttpMethod.PATCH, userId, mapOf("imageId" to imageIds[1])) },
                    ) shouldBe listOf(200, 200)
                    imageIds.map { statusOf(it) }.toSet() shouldBe setOf("DISCARDED", "UPLOADED")
                    val profileImageId = data(callMyProfile(HttpMethod.GET, userId)).path("profileImage").path("imageId").asString()
                    statusOf(profileImageId) shouldBe "UPLOADED"
                }

                test("로그인하지 않았거나 토큰의 회원이 없으면 401로 응답하고 사진을 연결하지 않는다") {
                    val userId = fixture.saveUser()
                    val imageId = fixture.saveImage(userId)

                    callMyProfile(HttpMethod.PATCH, null, mapOf("imageId" to imageId)).status shouldBe 401
                    callMyProfile(HttpMethod.PATCH, "missing-user", mapOf("imageId" to imageId)).status shouldBe 401
                    callMyProfile(HttpMethod.GET, "missing-user").status shouldBe 401
                    targetOf(imageId) shouldBe null
                }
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

    private fun issueSignUpUpload(
        login: LoginRequest,
        contentLength: Int = 100,
        contentType: String = "image/png",
    ): MockHttpServletResponse {
        val body = mapOf(
            "provider" to login.provider,
            "idToken" to login.idToken,
            "loginToken" to login.loginToken,
            "contentType" to contentType,
            "contentLength" to contentLength,
        )

        return postJson("/api/v1/users/profile-image/upload-url", body)
    }

    // 앱의 직접 PUT만 대역으로 처리하고 주소 발급과 실제 파일 검증은 운영 코드로 확인한다.
    private fun uploadSignUpImage(
        login: LoginRequest,
        bytes: ByteArray = profilePng(),
    ): String {
        val response = issueSignUpUpload(login, bytes.size)
        response.status shouldBe 201
        val upload = data(response)
        val imageId = upload.path("imageId").asString()
        val key = "images/signup/$imageId.png"
        URI(upload.path("uploadUrl").asString()).path.endsWith("/$key") shouldBe true
        fakeS3.put("proov-test-images", key, bytes, "image/png")

        return imageId
    }

    private fun profilePng(): ByteArray {
        val output = ByteArrayOutputStream()
        ImageIO.write(BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", output)

        return output.toByteArray()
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
        return mockMvc.patch("/api/v1/users/me") {
            header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(mapOf("nickname" to nickname))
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

    // 내 프로필 API를 회원 ID만 담은 JWT로 호출한다. 회원 ID가 없으면 로그인하지 않은 요청이다.
    private fun callMyProfile(
        method: HttpMethod,
        userId: String?,
        body: Any? = null,
    ): MockHttpServletResponse {
        val builder = MockMvcRequestBuilders.request(method, "/api/v1/users/me")
        if (userId != null) {
            builder.with(jwt().jwt { it.subject(userId) })
        }
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsBytes(body))
        }

        return mockMvc.perform(builder).andReturn().response
    }

    private fun nicknameOf(
        userId: String,
    ): String? {
        return database.queryForObject("select nickname from users where id = ?", String::class.java, userId)
    }

    // 사진이 연결된 대상을 "종류:ID"로 돌려준다. 연결되지 않았으면 null이다.
    private fun targetOf(
        imageId: String,
    ): String? {
        return database.queryForObject("select target_type || ':' || target_id from images where id = ?", String::class.java, imageId)
    }

    private fun statusOf(
        imageId: String,
    ): String? {
        return database.queryForObject("select status from images where id = ?", String::class.java, imageId)
    }
}
