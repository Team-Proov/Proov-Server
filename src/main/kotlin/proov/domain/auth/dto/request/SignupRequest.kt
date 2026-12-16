package proov.domain.auth.dto.request

import io.swagger.v3.oas.annotations.media.Schema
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

    // 로그인 API에 보낸 것과 같은 값이다. 미가입 계정의 로그인 시도는 가입이 끝날 때 사용 처리한다.
    @field:NotBlank
    @field:Size(max = 128)
    val loginToken: String,

    // Apple 로그인에서 ID 토큰과 함께 받은 인가 코드다. 미가입 계정의 로그인에서는 교환하지 않으므로 가입에 그대로 다시 보낸다.
    @field:Schema(description = "provider가 APPLE일 때 필수. 로그인 API에 보낸 것과 같은 인가 코드")
    @field:Size(max = 2_048)
    val authorizationCode: String? = null,
) {
    fun toCommand(): SignUpCommand {
        val socialProvider = ofIgnoreCase<SocialProvider>(provider)

        // Apple은 인가 코드가 있어야 탈퇴 때 연결을 해제할 수 있어 코드 없는 가입을 받지 않는다.
        if (socialProvider == SocialProvider.APPLE && authorizationCode.isNullOrBlank()) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        return SignUpCommand.of(socialProvider, idToken, nickname, loginToken, authorizationCode)
    }
}
