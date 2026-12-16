package proov.domain.auth.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant

// 로그인 요청을 연결하는 비밀값을 담으므로 자동 toString이 생기는 data class로 만들지 않는다.
@Schema(description = "소셜 로그인을 시작할 때 서버가 발급한 일회용 로그인 시도")
class LoginStartResponse private constructor(
    @field:Schema(description = "로그인 API와 회원가입 API의 loginToken에 그대로 보내는 값")
    val loginToken: String,

    @field:Schema(description = "소셜 SDK의 로그인 요청에 그대로 넣는 값. 한 번 더 해시하지 않음")
    val nonce: String,

    @field:Schema(description = "loginToken과 nonce의 만료 시각. 지나면 로그인 시작 API를 다시 호출")
    val expiresAt: Instant,
) {
    companion object {
        fun of(
            loginToken: String,
            nonce: String,
            expiresAt: Instant,
        ): LoginStartResponse {
            return LoginStartResponse(loginToken, nonce, expiresAt)
        }
    }
}
