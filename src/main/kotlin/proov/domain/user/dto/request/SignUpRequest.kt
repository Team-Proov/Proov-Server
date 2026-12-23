package proov.domain.user.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import proov.domain.user.dto.command.SignUpCommand
import proov.domain.user.entity.User
import proov.domain.user.enums.SocialProvider
import proov.global.common.extension.ofIgnoreCase
import proov.global.common.validation.ValidEnum
import proov.global.common.validation.ValidTimeZone
import java.time.ZoneId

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

    @field:Schema(description = "기기 시간대의 IANA 이름(예: Asia/Seoul). 생략하면 저장하지 않고 한국 시간으로 날짜를 계산")
    @field:ValidTimeZone
    val timeZone: String? = null,
) {
    fun toCommand(): SignUpCommand {
        return SignUpCommand.of(
            ofIgnoreCase<SocialProvider>(provider),
            idToken,
            nickname,
            loginToken,
            timeZone?.let { ZoneId.of(it) },
        )
    }
}
