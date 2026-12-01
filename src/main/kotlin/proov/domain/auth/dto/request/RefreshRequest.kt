package proov.domain.auth.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class RefreshRequest(
    @field:Schema(
        description = "가장 최근에 발급된 Refresh Token",
        nullable = false,
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    @field:NotBlank
    @field:Size(max = 128)
    val refreshToken: String?,
) {
    override fun toString(): String {
        return "RefreshRequest(refreshToken=[REDACTED])"
    }
}
