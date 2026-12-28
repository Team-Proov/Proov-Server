package proov.domain.home.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import java.time.LocalDate

// 홈 상단에 보이는 오늘 날짜와 오늘 인증한 공약 수다. 날짜는 회원 시간대 기준이다.
class HomeTodayVerificationResponse private constructor(
    @field:Schema(description = "회원 시간대 기준 오늘 날짜")
    val today: LocalDate,

    @field:Schema(description = "오늘 하루 목표 횟수를 모두 채운 공약 수. 주간 목표를 미리 채운 공약은 세지 않아 홈 완료 탭의 개수와 다를 수 있다")
    val verifiedPromiseCount: Int,
) {
    companion object {
        fun of(
            today: LocalDate,
            verifiedPromiseCount: Int,
        ): HomeTodayVerificationResponse {
            return HomeTodayVerificationResponse(today, verifiedPromiseCount)
        }
    }
}
