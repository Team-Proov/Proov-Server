package proov.domain.user.dto.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Size
import proov.domain.user.dto.command.UpdateProfileCommand
import proov.domain.user.entity.User
import proov.global.common.validation.ValidTimeZone
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.ZoneId

class UpdateProfileRequest(
    @field:Schema(description = "새 닉네임. 생략하면 현재 닉네임을 유지")
    @field:Size(max = User.MAX_RAW_NICKNAME_LENGTH)
    val nickname: String? = null,

    @field:Schema(description = "기기 시간대의 IANA 이름(예: Asia/Seoul). 생략하면 현재 시간대를 유지")
    @field:ValidTimeZone
    val timeZone: String? = null,
) {
    fun toCommand(): UpdateProfileCommand {
        // 바꿀 항목이 하나도 없는 저장은 받지 않는다.
        if (nickname == null && timeZone == null) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        // 닉네임을 보냈다면 가입과 같이 공백만 있는 값을 미입력으로 거절한다.
        if (nickname != null && nickname.isBlank()) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        return UpdateProfileCommand.of(
            nickname,
            timeZone?.let { ZoneId.of(it) },
        )
    }
}
