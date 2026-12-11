package proov.domain.auth.dto.request

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import proov.domain.auth.dto.command.SignUpCommand
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.global.common.extension.ofIgnoreCase
import proov.global.common.validation.ValidEnum
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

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

    @field:NotBlank
    @field:Size(max = 128)
    val loginToken: String,

    @field:Size(max = 2_048)
    val authorizationCode: String? = null,
) {
    fun toCommand(): SignUpCommand {
        val socialProvider = ofIgnoreCase<SocialProvider>(provider)
        if (socialProvider == SocialProvider.APPLE && authorizationCode.isNullOrBlank()) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        return SignUpCommand.of(socialProvider, idToken, nickname, loginToken, authorizationCode)
    }
}
