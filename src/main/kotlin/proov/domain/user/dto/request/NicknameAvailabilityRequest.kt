package proov.domain.user.dto.request

import jakarta.validation.constraints.NotBlank

data class NicknameAvailabilityRequest(
    @field:NotBlank
    val value: String,
)
