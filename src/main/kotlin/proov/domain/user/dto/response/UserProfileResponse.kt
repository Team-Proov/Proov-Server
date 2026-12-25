package proov.domain.user.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.user.entity.User
import proov.global.common.time.TimeZones

class UserProfileResponse private constructor(
    val id: String,
    val nickname: String,

    @field:Schema(description = "서버가 이 회원의 날짜를 계산할 때 쓰는 시간대의 IANA 이름. 저장한 적이 없으면 Asia/Seoul. 앱의 오늘 표시와 공약 날짜 선택도 기기 시간대가 아닌 이 값을 기준으로 함")
    val timeZone: String,
) {
    companion object {
        fun from(
            user: User,
        ): UserProfileResponse {
            // 시간대 변경이 거절되면 기기 시간대와 저장된 시간대가 다를 수 있어, 앱이 서버와 같은 날짜를 쓰도록 실제 기준을 알려 준다.
            val timeZone = user.timeZone ?: TimeZones.DEFAULT_USER_ZONE

            return UserProfileResponse(
                user.id,
                user.nickname,
                timeZone.id,
            )
        }
    }
}
