package proov.domain.user.dto.request

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import proov.domain.user.entity.User

data class NicknameAvailabilityRequest(
    @field:NotBlank
    @field:Size(max = User.MAX_RAW_NICKNAME_LENGTH)
    val value: String,
)
