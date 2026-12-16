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

    // 로그인 API에 보낸 것과 같은 값이다. 미가입 계정의 로그인 시도는 가입이 끝날 때 사용 처리한다.
    @field:NotBlank
    @field:Size(max = 128)
    val loginToken: String,
) {
    fun toCommand(): SignUpCommand {
        return SignUpCommand.of(
            ofIgnoreCase<SocialProvider>(provider),
            idToken,
            nickname,
            loginToken,
        )
    }
}
