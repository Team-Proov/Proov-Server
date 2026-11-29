package proov.domain.user.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class SignupRequest(
    @field:Schema(
        description = "로그인 결과로 받은 10분 유효 가입 토큰",
        nullable = false,
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    @field:NotBlank
    @field:Size(max = 128)
    val signupToken: String?,
    @field:Schema(
        description = "앞뒤·연속 공백 정리 후 1~15자. 전체 회원 중 유일",
        nullable = false,
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    @field:NotBlank
    @field:Size(max = 120)
    val nickname: String?,
) {
    override fun toString(): String {
        return "SignupRequest(signupToken=[REDACTED])"
    }
}
