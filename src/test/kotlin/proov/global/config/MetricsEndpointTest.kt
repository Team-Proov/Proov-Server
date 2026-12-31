package proov.global.config

import io.hypersistence.tsid.TSID
import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import proov.common.IntegrationSpec
import proov.domain.auth.component.RandomTokenGenerator
import proov.domain.auth.entity.RefreshToken
import proov.domain.auth.repository.RefreshTokenRepository
import proov.domain.user.repository.UserRepository
import proov.fixtures.userFixture
import proov.global.auth.jwt.components.AccessTokenGenerator
import java.time.Instant

@ApplyExtension(SpringExtension::class)
@TestPropertySource(
    properties = [
        "proov.monitoring.metrics-username=metrics-collector",
        "proov.monitoring.metrics-password=metrics-test-password",
    ],
)
class MetricsEndpointTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val accessTokenGenerator: AccessTokenGenerator,
    @Autowired private val userRepository: UserRepository,
    @Autowired private val refreshTokenRepository: RefreshTokenRepository,
) : IntegrationSpec() {
    init {
        context("GET /actuator/prometheus 접근 제한") {
            test("인증 정보가 없으면 401과 Basic 인증 안내를 반환한다") {
                val response = mockMvc.get(METRICS_PATH).andReturn().response

                response.status shouldBe 401
                response.getHeader(HttpHeaders.WWW_AUTHENTICATE).orEmpty().shouldStartWith("Basic")
            }

            test("비밀번호가 틀리면 401을 반환한다") {
                scrape(USERNAME, "wrong-password").status shouldBe 401
            }

            test("사용자 이름이 틀리면 401을 반환한다") {
                scrape("another-collector", PASSWORD).status shouldBe 401
            }

            test("앱 사용자에게 발급한 Access Token으로는 열 수 없고 Basic 인증을 요구한다") {
                val accessToken = issueAccessToken()

                // 같은 토큰이 앱 API에서는 통과하는 유효한 토큰인지 먼저 확인한다.
                getWithToken(PROTECTED_API_PATH, accessToken).status shouldBe 200

                val response = getWithToken(METRICS_PATH, accessToken)

                response.status shouldBe 401
                response.getHeader(HttpHeaders.WWW_AUTHENTICATE).orEmpty().shouldStartWith("Basic")
            }

            test("상태 확인 경로는 인증 없이 열려 있다") {
                mockMvc.get("/actuator/health").andReturn().response.status shouldBe 200
            }
        }

        context("GET /actuator/prometheus 지표") {
            test("수집 계정으로 요청하면 HTTP 요청, 오류 코드, JVM, 커넥션 풀 지표를 서비스 이름 태그와 함께 반환한다") {
                // 요청 지표와 오류 지표는 첫 요청이 끝난 뒤에 생기므로 실패하는 요청을 먼저 한 번 보낸다.
                mockMvc.get(PROTECTED_API_PATH).andReturn().response.status shouldBe 401

                val response = scrape(USERNAME, PASSWORD)

                response.status shouldBe 200
                val metrics = response.contentAsString
                metrics.shouldContain("http_server_requests_seconds_count{")
                metrics.shouldContain("http_server_requests_seconds_bucket{")
                metrics.shouldContain("proov_api_errors_total{")
                metrics.shouldContain("jvm_memory_used_bytes{")
                metrics.shouldContain("jvm_gc_")
                metrics.shouldContain("hikaricp_connections_active{")
                metrics.shouldContain("application=\"proov-server\"")
            }

            test("아직 발생하지 않은 오류도 첫 수집부터 0건으로 노출한다") {
                val metrics = scrape(USERNAME, PASSWORD).contentAsString
                val counter = metrics.lineSequence().single {
                    it.startsWith("proov_api_errors_total{") && it.contains("code=\"INVITE_CODE_GENERATION_FAILED\"")
                }

                counter.substringAfterLast(' ').toDouble() shouldBe 0.0
            }

            test("API가 실패하면 그 오류 코드의 실패 횟수가 1 늘어난다") {
                mockMvc.get(PROTECTED_API_PATH).andReturn().response.status shouldBe 401
                val countBefore = unauthorizedErrorCount()

                mockMvc.get(PROTECTED_API_PATH).andReturn().response.status shouldBe 401

                unauthorizedErrorCount() shouldBe countBefore + 1
            }
        }
    }

    private fun scrape(
        username: String,
        password: String,
    ): MockHttpServletResponse {
        return mockMvc.get(METRICS_PATH) {
            with(httpBasic(username, password))
        }.andReturn().response
    }

    private fun getWithToken(
        path: String,
        token: String,
    ): MockHttpServletResponse {
        return mockMvc.get(path) {
            header(HttpHeaders.AUTHORIZATION, "Bearer $token")
        }.andReturn().response
    }

    // 회원과 로그인 세션을 저장하고 로그인 API와 같은 발급기로 Access Token을 만든다.
    private fun issueAccessToken(): String {
        val user = userRepository.saveAndFlush(userFixture())
        val session = refreshTokenRepository.saveAndFlush(
            RefreshToken.create(
                userId = user.id,
                sessionId = TSID.Factory.getTsid().toString(),
                tokenHash = RandomTokenGenerator.hash(RandomTokenGenerator.generate()),
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )

        return accessTokenGenerator.generate(session.userId, session.sessionId, session.expiresAt).value
    }

    // 지표 응답에서 UNAUTHORIZED 오류 횟수 한 줄을 찾아 값을 읽는다.
    private fun unauthorizedErrorCount(): Double {
        val metricLine = scrape(USERNAME, PASSWORD).contentAsString.lines().single { line ->
            line.startsWith("proov_api_errors_total{") && line.contains("code=\"UNAUTHORIZED\"") && line.contains("status=\"401\"")
        }

        return metricLine.substringAfterLast(' ').toDouble()
    }

    companion object {
        private const val METRICS_PATH = "/actuator/prometheus"
        private const val PROTECTED_API_PATH = "/api/v1/users/me"
        private const val USERNAME = "metrics-collector"
        private const val PASSWORD = "metrics-test-password"
    }
}
