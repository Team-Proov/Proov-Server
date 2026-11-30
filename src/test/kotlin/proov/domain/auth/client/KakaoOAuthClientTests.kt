package proov.domain.auth.client

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestTemplate
import proov.global.config.OAuthProperties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import tools.jackson.databind.json.JsonMapper

class KakaoOAuthClientTests : StringSpec({
    "서버 Admin Key와 사용자의 소셜 ID로 연결을 해제한다" {
        val restTemplate = RestTemplate()
        val server = MockRestServiceServer.bindTo(restTemplate).build()
        server.expect(requestTo(KakaoOAuthClient.UNLINK_ENDPOINT))
            .andExpect(header("Authorization", "KakaoAK server-only-key"))
            .andExpect(content().string("target_id_type=user_id&target_id=123456"))
            .andRespond(withSuccess("""{"id":123456}""", MediaType.APPLICATION_JSON))
        KakaoOAuthClient(OAuthProperties(kakao = OAuthProperties.Kakao(adminKey = "server-only-key")), restTemplate, JsonMapper.builder().build()).unlink("123456")
        server.verify()
    }
    "이미 해제된 사용자만 멱등 성공으로 처리하고 인증 오류는 실패로 남긴다" {
        for ((code, succeeds) in listOf(-101 to true, -401 to false)) {
            val restTemplate = RestTemplate()
            val server = MockRestServiceServer.bindTo(restTemplate).build()
            server.expect(requestTo(KakaoOAuthClient.UNLINK_ENDPOINT))
                .andRespond(withBadRequest().contentType(MediaType.APPLICATION_JSON).body("""{"code":$code}"""))
            val client = KakaoOAuthClient(OAuthProperties(kakao = OAuthProperties.Kakao(adminKey = "server-only-key")), restTemplate, JsonMapper.builder().build())
            if (succeeds) client.unlink("123456") else
                shouldThrow<CustomException> { client.unlink("123456") }.errorCode shouldBe ErrorCode.SOCIAL_LOGIN_UNAVAILABLE
        }
    }
})
