package proov.domain.user.dto.request

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import proov.domain.user.dto.command.UpdateProfileCommand
import proov.domain.user.entity.User

class UpdateProfileRequest(
    @field:NotBlank
    @field:Size(max = User.MAX_RAW_NICKNAME_LENGTH)
    val nickname: String,
) {
    fun toCommand(): UpdateProfileCommand {
        return UpdateProfileCommand.of(nickname)
    }
}
