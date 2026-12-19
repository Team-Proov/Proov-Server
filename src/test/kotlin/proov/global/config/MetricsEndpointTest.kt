package proov.global.config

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

@ApplyExtension(SpringExtension::class)
@TestPropertySource(
    properties = [
        "proov.monitoring.metrics-username=metrics-collector",
        "proov.monitoring.metrics-password=metrics-test-password",
    ],
)
class MetricsEndpointTest(
    @Autowired private val mockMvc: MockMvc,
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

            test("앱 사용자의 Bearer 토큰으로는 열 수 없다") {
                val response = mockMvc.get(METRICS_PATH) {
                    header(HttpHeaders.AUTHORIZATION, "Bearer any-access-token")
                }.andReturn().response

                response.status shouldBe 401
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
