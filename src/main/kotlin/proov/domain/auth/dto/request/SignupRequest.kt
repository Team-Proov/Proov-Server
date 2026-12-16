package proov.domain.auth.dto.request

import io.swagger.v3.oas.annotations.media.Schema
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

    @field:Schema(description = "기기 시간대의 IANA 지역 이름(예: Asia/Seoul). 생략하면 저장하지 않고 한국 시간으로 날짜를 계산")
    val timeZone: String? = null,
) {
    fun toCommand(): SignUpCommand {
        return SignUpCommand.of(
            ofIgnoreCase<SocialProvider>(provider),
            idToken,
            nickname,
            timeZone?.let { User.parseTimeZone(it) },
        )
    }
}
