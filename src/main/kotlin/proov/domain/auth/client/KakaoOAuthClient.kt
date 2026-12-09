package proov.domain.auth.client

import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestOperations
import proov.global.config.OAuthProperties
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

class KakaoOAuthClient(
    private val properties: OAuthProperties,
    private val restOperations: RestOperations,
    private val jsonMapper: JsonMapper,
) {
    fun unlink(
        socialId: String,
    ) {
        if (properties.kakao.adminKey.isBlank()) {
            throw CustomException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
        }
        val form = LinkedMultiValueMap<String, String>().apply {
            add("target_id_type", "user_id")
            add("target_id", socialId)
        }
        val headers = HttpHeaders().apply {
            contentType = MediaType.APPLICATION_FORM_URLENCODED
            set(
                HttpHeaders.AUTHORIZATION,
                "KakaoAK " + properties.kakao.adminKey,
            )
        }
        try {
            val response = restOperations.postForObject(
                UNLINK_ENDPOINT,
                HttpEntity(form, headers),
                JsonNode::class.java,
            )
            if (response?.path("id")?.asString() != socialId) {
                throw CustomException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
            }
        } catch (exception: HttpClientErrorException) {
            // 응답 유실 뒤 재시도한 이미 연결 해제된 사용자는 성공으로 간주한다. 인증 오류는 성공 처리하지 않는다.
            val code = runCatching { jsonMapper.readTree(exception.responseBodyAsString).path("code").asInt() }.getOrNull()
            if (exception.statusCode.value() == 400 && code == -101) {
                return
            }
            throw CustomException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
        } catch (exception: RestClientException) {
            throw CustomException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
        }
    }

    companion object {
        const val UNLINK_ENDPOINT = "https://kapi.kakao.com/v1/user/unlink"
    }
}
