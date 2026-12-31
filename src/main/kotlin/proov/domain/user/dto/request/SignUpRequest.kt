package proov.domain.user.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import proov.domain.user.dto.command.SignUpCommand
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

    @field:Schema(
        description = "같은 가입 시도에서 업로드한 프로필 사진 ID. 생략하면 기본 이미지로 가입",
        requiredMode = Schema.RequiredMode.NOT_REQUIRED,
    )
    val imageId: String? = null,
) {
    fun toCommand(): SignUpCommand {
        return SignUpCommand.of(
            ofIgnoreCase<SocialProvider>(provider),
            idToken,
            nickname,
            loginToken,
            imageId,
        )
    }
}
