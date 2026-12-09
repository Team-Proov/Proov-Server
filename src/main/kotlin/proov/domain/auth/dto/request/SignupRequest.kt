package proov.domain.auth.dto.request

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import proov.domain.auth.dto.command.SignUpCommand
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.global.common.extension.ofIgnoreCase
import proov.global.common.validation.ValidEnum

class SignUpRequest(
    @field:NotBlank
    @field:ValidEnum(SocialProvider::class)
    val provider: String,

    @field:NotBlank
    @field:Size(max = 16_384)
    val idToken: String,

    @field:NotBlank
    @field:Size(max = User.MAX_RAW_NICKNAME_LENGTH)
    val nickname: String,
) {
    fun toCommand(): SignUpCommand {
        return SignUpCommand.of(
            ofIgnoreCase<SocialProvider>(provider),
            idToken,
            nickname,
        )
    }
}
