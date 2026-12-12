package proov.global.exception

import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.json.JsonMapper

@WebMvcTest(controllers = [ExceptionProbeController::class])
@AutoConfigureMockMvc(addFilters = false)
@ApplyExtension(SpringExtension::class)
class GlobalExceptionHandlerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
) : FunSpec({

    context("공통 HTTP 오류 응답") {
        test("지원하지 않는 메서드는 405와 Allow 헤더를 유지한다") {
            val response = mockMvc.post("/exception-probe").andReturn().response

            response.status shouldBe HttpStatus.METHOD_NOT_ALLOWED.value()
            response.getHeader("Allow")?.contains("GET") shouldBe true
            jsonMapper.readTree(response.contentAsString).path("code").asString() shouldBe "METHOD_NOT_ALLOWED"
        }

        test("지원하지 않는 응답 형식이면 406을 반환한다") {
            val response = mockMvc.get("/exception-probe") {
                accept = MediaType.APPLICATION_XML
            }.andReturn().response

            response.status shouldBe HttpStatus.NOT_ACCEPTABLE.value()
        }

        test("지원하지 않는 본문 형식이면 415를 반환한다") {
            val response = mockMvc.post("/exception-probe-json") {
                contentType = MediaType.TEXT_PLAIN
                content = "text"
            }.andReturn().response

            response.status shouldBe HttpStatus.UNSUPPORTED_MEDIA_TYPE.value()
            jsonMapper.readTree(response.contentAsString).path("code").asString() shouldBe "UNSUPPORTED_MEDIA_TYPE"
        }

        test("잘못된 JSON이면 400 입력 오류로 처리한다") {
            val response = mockMvc.post("/exception-probe-json") {
                contentType = MediaType.APPLICATION_JSON
                content = "{"
            }.andReturn().response

            response.status shouldBe HttpStatus.BAD_REQUEST.value()
            jsonMapper.readTree(response.contentAsString).path("code").asString() shouldBe "INVALID_INPUT"
        }

        test("없는 경로면 404를 반환한다") {
            val response = mockMvc.get("/no-such-path").andReturn().response

            response.status shouldBe HttpStatus.NOT_FOUND.value()
            jsonMapper.readTree(response.contentAsString).path("code").asString() shouldBe "RESOURCE_NOT_FOUND"
        }

        test("도메인 예외도 같은 JSON 형식으로 반환한다") {
            val response = mockMvc.get("/exception-probe-custom").andReturn().response
            val body = jsonMapper.readTree(response.contentAsString)

            response.status shouldBe HttpStatus.CONFLICT.value()
            body.path("status").asInt() shouldBe HttpStatus.CONFLICT.value()
            body.path("code").asString() shouldBe "CONFLICT"
            body.has("data") shouldBe false
        }

        test("공개 부가 정보만 오류 응답에 추가하고 내부 상세와 원인 예외는 노출하지 않는다") {
            val response = mockMvc.get("/exception-probe-custom-with-data").andReturn().response
            val body = jsonMapper.readTree(response.contentAsString)

            response.status shouldBe HttpStatus.CONFLICT.value()
            body.path("code").asString() shouldBe "CONFLICT"
            body.path("message").asString() shouldBe ErrorCode.CONFLICT.message
            body.path("data").path("retryAllowed").asBoolean() shouldBe true
            body.properties().map { it.key }.toSet() shouldBe setOf("status", "code", "message", "data")
        }
    }
})

@RestController
class ExceptionProbeController {
    @GetMapping(
        "/exception-probe",
        produces = [MediaType.APPLICATION_JSON_VALUE],
    )
    fun get(): Map<String, String> {
        return mapOf("result" to "ok")
    }

    @PostMapping(
        "/exception-probe-json",
        consumes = [MediaType.APPLICATION_JSON_VALUE],
    )
    fun post(
        @RequestBody body: Map<String, String>,
    ): Map<String, String> {
        return body
    }

    @GetMapping("/exception-probe-custom")
    fun custom(): Nothing {
        return throw CustomException(ErrorCode.CONFLICT)
    }

    @GetMapping("/exception-probe-custom-with-data")
    fun customWithData(): Nothing {
        throw CustomException(
            ErrorCode.CONFLICT,
            detail = "internal detail",
            cause = IllegalStateException("internal cause"),
            data = mapOf("retryAllowed" to true),
        )
    }
}
