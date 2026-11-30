package proov.domain.auth.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant

@ConsistentCopyVisibility
data class LoginChallengeResponse private constructor(
    @field:Schema(description = "로그인 요청에 제출할 일회용 토큰", requiredMode = Schema.RequiredMode.REQUIRED)
    val loginToken: String,
    @field:Schema(description = "SDK의 nonce에 그대로 전달할 값. 추가 해시하지 않음", requiredMode = Schema.RequiredMode.REQUIRED)
    val nonce: String,
    @field:Schema(description = "로그인 시도 만료 시각 (UTC)", requiredMode = Schema.RequiredMode.REQUIRED)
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

    override fun toString(): String {
        return "LoginChallengeResponse(credentials=[REDACTED])"
    }
}
