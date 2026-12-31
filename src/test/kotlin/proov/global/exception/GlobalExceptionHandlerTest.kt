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
import org.springframework.web.multipart.MaxUploadSizeExceededException
import org.springframework.web.multipart.MultipartException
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
        }

        test("multipart 한도를 넘어 컨트롤러에 닿지 못한 요청도 사진 크기 초과와 같은 413으로 응답한다") {
            val response = mockMvc.get("/exception-probe-upload-limit").andReturn().response

            response.status shouldBe HttpStatus.PAYLOAD_TOO_LARGE.value()
            jsonMapper.readTree(response.contentAsString).path("code").asString() shouldBe "IMAGE_SIZE_EXCEEDED"
        }

        test("경계가 없거나 잘려 읽을 수 없는 multipart 본문은 서버 오류가 아닌 400 INVALID_INPUT으로 응답한다") {
            val response = mockMvc.get("/exception-probe-multipart").andReturn().response

            response.status shouldBe HttpStatus.BAD_REQUEST.value()
            jsonMapper.readTree(response.contentAsString).path("code").asString() shouldBe "INVALID_INPUT"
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

    @GetMapping("/exception-probe-upload-limit")
    fun uploadLimit(): Nothing {
        return throw MaxUploadSizeExceededException(10_000_000)
    }

    @GetMapping("/exception-probe-multipart")
    fun multipart(): Nothing {
        return throw MultipartException("Failed to parse multipart servlet request")
    }
}
