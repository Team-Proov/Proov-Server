package proov.domain.user.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant

// 시간대 변경을 거절할 때 오류 응답의 data에 담아 앱이 다시 보낼 시각을 알려 준다.
@Schema(description = "시간대 변경 거절 시 앱이 다시 보낼 시점을 정할 정보")
class TimeZoneChangeRejectedResponse private constructor(
    @field:Schema(description = "시간대를 다시 바꿀 수 있는 시각(UTC)")
    val nextChangeableAt: Instant,
) {
    companion object {
        fun of(
            nextChangeableAt: Instant,
        ): TimeZoneChangeRejectedResponse {
            return TimeZoneChangeRejectedResponse(nextChangeableAt)
        }
    }
}
