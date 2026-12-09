package proov.domain.auth.dto.request

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

class RefreshTokenRequest(
    @field:NotBlank
    @field:Size(min = 1, max = 128)
    val refreshToken: String,
)
