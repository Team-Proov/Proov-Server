package proov

import org.hamcrest.Matchers.containsString
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.StringSpec
import io.kotest.extensions.spring.SpringExtension
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

@WebMvcTest(controllers = [ExceptionProbeController::class])
@AutoConfigureMockMvc(addFilters = false)
@ApplyExtension(SpringExtension::class)
class GlobalExceptionHandlerTests(
    @Autowired private val mockMvc: MockMvc,
) : StringSpec({

    "지원하지 않는 메서드는 405와 Allow 헤더를 유지한다" {
        mockMvc.perform(post("/exception-probe"))
            .andExpect(status().isMethodNotAllowed)
            .andExpect(header().string("Allow", containsString("GET")))
            .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"))
            .andExpect(jsonPath("$.status").value(405))
    }

    "요청한 응답 형식을 지원하지 않으면 406을 반환한다" {
        mockMvc.perform(get("/exception-probe").accept(MediaType.APPLICATION_XML))
            .andExpect(status().isNotAcceptable)
    }

    "지원하지 않는 본문 형식은 415를 반환한다" {
        mockMvc.perform(post("/exception-probe-json").contentType(MediaType.TEXT_PLAIN).content("text"))
            .andExpect(status().isUnsupportedMediaType)
            .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"))
            .andExpect(jsonPath("$.status").value(415))
    }

    "잘못된 JSON은 400 입력 오류로 처리한다" {
        mockMvc.perform(post("/exception-probe-json").contentType(MediaType.APPLICATION_JSON).content("{"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    "없는 경로는 404를 반환한다" {
        mockMvc.perform(get("/no-such-path"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"))
    }

    "직접 발생한 도메인 오류도 같은 응답 형식을 쓴다" {
        mockMvc.perform(get("/exception-probe-custom"))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("CONFLICT"))
            .andExpect(jsonPath("$.status").value(409))
    }
})

@RestController
class ExceptionProbeController {
    @GetMapping("/exception-probe", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun get(): Map<String, String> {
        return mapOf("result" to "ok")
    }

    @PostMapping("/exception-probe-json", consumes = [MediaType.APPLICATION_JSON_VALUE])
    fun post(
        @RequestBody body: Map<String, String>,
    ): Map<String, String> {
        return body
    }

    @GetMapping("/exception-probe-custom")
    fun custom(): Nothing {
        throw CustomException(ErrorCode.CONFLICT)
    }
}
