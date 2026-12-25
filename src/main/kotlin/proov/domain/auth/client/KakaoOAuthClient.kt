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
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

// Kakao의 연결 해제 API를 호출한다. 탈퇴한 회원의 Access Token 없이 앱의 Admin Key와 회원번호로 요청한다.
// 외부 호출이므로 호출하는 쪽이 DB 트랜잭션 밖에서 실행한다.
class KakaoOAuthClient(
    private val properties: OAuthProperties,
    private val restOperations: RestOperations,
    private val jsonMapper: JsonMapper,
) {
    fun unlink(
        socialId: String,
    ) {
        // Kakao 로그인을 켠 환경은 시작할 때 키를 요구한다. 설정에서 Kakao를 뺀 뒤 남은 작업은 키가 없어 실패로 남긴다.
        if (properties.kakao.adminKey.isBlank()) {
            throw CustomException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
        }

        val form = LinkedMultiValueMap<String, String>()
        form.add("target_id_type", "user_id")
        form.add("target_id", socialId)
        val authorization = ADMIN_KEY_SCHEME + properties.kakao.adminKey
        val headers = HttpHeaders()
        headers.contentType = MediaType.APPLICATION_FORM_URLENCODED
        headers.set(HttpHeaders.AUTHORIZATION, authorization)
        val request = HttpEntity(form, headers)

        val response = try {
            restOperations.postForObject(
                UNLINK_ENDPOINT,
                request,
                JsonNode::class.java,
            )
        } catch (exception: HttpClientErrorException) {
            // 응답을 놓쳐 다시 요청하면 이미 연결이 끊긴 회원이라는 -101 오류가 온다. 이 경우만 해제된 것으로 본다.
            if (isAlreadyUnlinked(exception)) {
                return
            }

            // Admin Key 오류 같은 그 밖의 거절은 해제된 것으로 처리하지 않고 재시도 대상으로 남긴다.
            throw CustomException(
                ErrorCode.SOCIAL_LOGIN_UNAVAILABLE,
                cause = exception,
            )
        } catch (exception: RestClientException) {
            throw CustomException(
                ErrorCode.SOCIAL_LOGIN_UNAVAILABLE,
                cause = exception,
            )
        }

        // 성공 응답은 연결을 끊은 회원번호를 돌려준다. 요청한 회원과 다르면 해제를 확인하지 못한 것으로 본다.
        if (response?.path("id")?.asString("") != socialId) {
            throw CustomException(ErrorCode.SOCIAL_LOGIN_UNAVAILABLE)
        }
    }

    private fun isAlreadyUnlinked(
        exception: HttpClientErrorException,
    ): Boolean {
        val providerErrorCode = try {
            jsonMapper.readTree(exception.responseBodyAsByteArray).path("code").asInt(0)
        } catch (_: JacksonException) {
            0
        }

        return exception.statusCode.value() == 400 && providerErrorCode == NOT_REGISTERED_USER_CODE
    }

    companion object {
        const val UNLINK_ENDPOINT = "https://kapi.kakao.com/v1/user/unlink"
        private const val ADMIN_KEY_SCHEME = "KakaoAK "
        private const val NOT_REGISTERED_USER_CODE = -101
    }
}
