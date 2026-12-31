package proov.global.config

import io.kotest.core.extensions.ApplyExtension
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import proov.common.IntegrationSpec

// METRICS_PASSWORD를 주입하지 않은 서버(기본 설정)의 동작이다. 서버는 그대로 뜨고 지표 경로만 닫혀 있어야 한다.
@ApplyExtension(SpringExtension::class)
@TestPropertySource(properties = ["proov.monitoring.metrics-password="])
class MetricsEndpointWithoutPasswordTest(
    @Autowired private val mockMvc: MockMvc,
) : IntegrationSpec() {
    init {
        context("수집 계정 비밀번호를 설정하지 않은 서버의 GET /actuator/prometheus") {
            test("빈 비밀번호를 보내도 401을 반환한다") {
                val response = mockMvc.get("/actuator/prometheus") {
                    with(httpBasic(DEFAULT_USERNAME, ""))
                }.andReturn().response

                response.status shouldBe 401
            }

            test("어떤 비밀번호를 보내도 401을 반환한다") {
                val response = mockMvc.get("/actuator/prometheus") {
                    with(httpBasic(DEFAULT_USERNAME, "any-password"))
                }.andReturn().response

                response.status shouldBe 401
            }

            test("서버는 정상적으로 뜨고 상태 확인 경로는 열려 있다") {
                mockMvc.get("/actuator/health").andReturn().response.status shouldBe 200
            }
        }
    }

    companion object {
        private const val DEFAULT_USERNAME = "prometheus"
    }
}
