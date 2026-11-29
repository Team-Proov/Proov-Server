package proov.domain.auth.dto.response

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.media.Schema
import proov.global.auth.jwt.dto.TokenDto
import java.time.Instant

@JsonInclude(JsonInclude.Include.NON_NULL)
@ConsistentCopyVisibility
data class LoginResponse private constructor(
    @field:Schema(
        description = "로그인 결과",
        allowableValues = ["SIGNED_IN", "SIGNUP_REQUIRED"],
        nullable = false,
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val status: String,
    @field:Schema(description = "SIGNED_IN일 때만 포함", nullable = true)
    val tokens: TokenResponse?,
    @field:Schema(description = "SIGNUP_REQUIRED일 때 회원가입에 제출", nullable = true)
    val signupToken: String?,
    @field:Schema(description = "가입 대기 만료 시각 (UTC)", nullable = true)
    val signupTokenExpiresAt: Instant?,
) {
    companion object {
        fun signedIn(
            tokens: TokenResponse,
        ): LoginResponse {
            return LoginResponse("SIGNED_IN", tokens, null, null)
        }

        fun signupRequired(
            signupToken: TokenDto,
        ): LoginResponse {
            return LoginResponse("SIGNUP_REQUIRED", null, signupToken.value, signupToken.expiresAt)
        }
    }

    override fun toString(): String {
        return "LoginResponse(status=$status, credentials=[REDACTED])"
    }
}
