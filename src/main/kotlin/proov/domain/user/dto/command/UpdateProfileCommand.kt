package proov.domain.user.dto.command

import java.time.ZoneId

// 이번에 바꿀 항목만 담는다. null인 항목은 현재 값을 유지한다.
class UpdateProfileCommand private constructor(
    val nickname: String?,
    val timeZone: ZoneId?,
) {
    companion object {
        fun of(
            nickname: String?,
            timeZone: ZoneId?,
        ): UpdateProfileCommand {
            return UpdateProfileCommand(nickname, timeZone)
        }
    }
}
