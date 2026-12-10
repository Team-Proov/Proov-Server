package proov.global.auth.jwt.handler

import io.hypersistence.tsid.TSID
import io.kotest.assertions.assertSoftly
import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import proov.common.IntegrationSpec
import proov.config.SecurityProbeConfig
import proov.domain.auth.component.RandomTokenGenerator
import proov.domain.auth.entity.RefreshToken
import proov.domain.auth.repository.RefreshTokenRepository
import proov.domain.user.repository.UserRepository
import proov.fixtures.userFixture
import proov.global.auth.jwt.components.AccessTokenClaims
import proov.global.auth.jwt.components.AccessTokenGenerator
import proov.global.exception.ErrorCode
import tools.jackson.databind.json.JsonMapper
import java.time.Instant

@ApplyExtension(SpringExtension::class)
@Import(SecurityProbeConfig::class)
class JwtSecurityIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val accessTokenGenerator: AccessTokenGenerator,
    @Autowired private val jwtEncoder: JwtEncoder,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val userRepository: UserRepository,
    @Autowired private val refreshTokenRepository: RefreshTokenRepository,
) : IntegrationSpec() {
    init {
        context("로그인이 필요한 API의 Access Token 인증") {
            test("우리 토큰으로 회원 IDX를 확인한다") {
                // given
                val session = createSession()
                val token = accessTokenGenerator.generate(session.userId, session.sessionId, session.expiresAt).value

                // when
                val response = getWithToken("/test/me", token)

                // then
                response.status shouldBe HttpStatus.OK.value()
                jsonMapper.readTree(response.contentAsString).path("userId").asString() shouldBe session.userId
            }

            test("토큰이 없으면 401 UNAUTHORIZED를 반환한다") {
                val response = mockMvc.get("/test/me").andReturn().response

                assertError(response, ErrorCode.UNAUTHORIZED)
            }

            test("JWT 형식이 아니면 401 INVALID_TOKEN을 반환한다") {
                val response = getWithToken("/test/me", "not-a-jwt")

                assertError(response, ErrorCode.INVALID_TOKEN)
            }

            test("서명이 바뀐 토큰이면 401 INVALID_TOKEN을 반환한다") {
                // given
                val session = createSession()
                val token = accessTokenGenerator.generate(session.userId, session.sessionId, session.expiresAt).value
                val tamperedToken = token.substringBeforeLast('.') + ".AAAA"

                // when
                val response = getWithToken("/test/me", tamperedToken)

                // then
                assertError(response, ErrorCode.INVALID_TOKEN)
            }

            test("발급자가 다르면 401 INVALID_TOKEN을 반환한다") {
                val response = getWithToken(
                    "/test/me",
                    accessToken { issuer("another-service") },
                )

                assertError(response, ErrorCode.INVALID_TOKEN)
            }

            test("만료된 토큰이면 401 EXPIRED_TOKEN을 반환한다") {
                val token = accessToken {
                    issuedAt(Instant.now().minusSeconds(7200))
                    expiresAt(Instant.now().minusSeconds(3600))
                }
                val response = getWithToken("/test/me", token)

                assertError(response, ErrorCode.EXPIRED_TOKEN)
            }

            test("회원 IDX가 없으면 프로필 컨트롤러에 도달하기 전에 거절한다") {
                val token = accessToken { claims { it.remove("sub") } }

                assertError(
                    getWithToken("/api/v1/users/me", token),
                    ErrorCode.INVALID_TOKEN,
                )
            }

            test("회원 IDX가 공백이면 프로필 컨트롤러에 도달하기 전에 거절한다") {
                val token = accessToken { subject("   ") }

                assertError(
                    getWithToken("/api/v1/users/me", token),
                    ErrorCode.INVALID_TOKEN,
                )
            }

            test("만료 시각이 없으면 401 INVALID_TOKEN을 반환한다") {
                val token = accessToken { claims { it.remove("exp") } }
                val response = getWithToken("/test/me", token)

                assertError(response, ErrorCode.INVALID_TOKEN)
            }
        }

        context("경로 권한 검사") {
            test("인증됐지만 권한이 부족하면 403 FORBIDDEN을 반환한다") {
                val session = createSession()
                val response = getWithToken(
                    "/test/admin",
                    accessTokenGenerator.generate(session.userId, session.sessionId, session.expiresAt).value,
                )

                assertError(response, ErrorCode.FORBIDDEN)
            }

            test("인증되지 않았으면 권한 검사에서도 401 UNAUTHORIZED를 반환한다") {
                val response = mockMvc.get("/test/admin").andReturn().response

                assertError(response, ErrorCode.UNAUTHORIZED)
            }

            test("요구한 권한이 있으면 요청을 허용한다") {
                val response = getWithToken(
                    "/test/admin",
                    accessToken {
                        claim("scope", "admin")
                    },
                )

                response.status shouldBe HttpStatus.OK.value()
            }
        }
    }

    private fun getWithToken(
        path: String,
        token: String,
    ): MockHttpServletResponse {
        return mockMvc.get(path) {
            header(
                HttpHeaders.AUTHORIZATION,
                "Bearer $token",
            )
        }.andReturn().response
    }

    private fun accessToken(
        customize: JwtClaimsSet.Builder.() -> Unit,
    ): String {
        val session = createSession()
        val claims = JwtClaimsSet.builder()
            .issuer("proov")
            .subject(session.userId)
            .claim(AccessTokenClaims.SESSION_ID, session.sessionId)
            .claim(AccessTokenClaims.TOKEN_TYPE, AccessTokenClaims.ACCESS)
            .issuedAt(Instant.now().minusSeconds(60))
            .expiresAt(Instant.now().plusSeconds(3600))
            .apply(customize)
            .build()
        val header = JwsHeader.with(MacAlgorithm.HS256).build()

        return jwtEncoder.encode(
            JwtEncoderParameters.from(header, claims),
        ).tokenValue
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
        }
    }

    private fun createSession(): RefreshToken {
        val user = userRepository.saveAndFlush(userFixture())

        return refreshTokenRepository.saveAndFlush(
            RefreshToken.create(
                userId = user.id,
                sessionId = TSID.Factory.getTsid().toString(),
                tokenHash = RandomTokenGenerator.hash(RandomTokenGenerator.generate()),
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )
    }
}
