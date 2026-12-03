package proov.domain.auth.dto.response

import java.time.Instant

// 로그인 요청을 연결하는 비밀값이므로 자동 toString이 생기는 data class로 만들지 않는다.
class LoginChallengeResponse private constructor(
    val loginToken: String,

    val nonce: String,

    val expiresAt: Instant,
) {
    companion object {
        fun of(
            loginToken: String,
            nonce: String,
            expiresAt: Instant,
        ): LoginChallengeResponse {
            return LoginChallengeResponse(loginToken, nonce, expiresAt)
        }
    }
}
