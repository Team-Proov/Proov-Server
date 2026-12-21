package proov.domain.home.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import java.time.LocalDate
import proov.domain.home.dto.projection.HomeVerificationProjection

// 홈 상단에 보이는 오늘의 인증 현황이다. 날짜는 회원 시간대 기준이다.
class HomeTodayVerificationResponse private constructor(
    @field:Schema(description = "회원 시간대 기준 오늘 날짜")
    val today: LocalDate,

    @field:Schema(description = "오늘 한 번 이상 인증한 공약 수")
    val verifiedPromiseCount: Int,

    @field:Schema(description = "오늘 올린 인증 수. 한 공약에 두 번 올리면 2")
    val verificationCount: Int,
) {
    companion object {
        fun from(
            today: LocalDate,
            todayVerifications: List<HomeVerificationProjection>,
        ): HomeTodayVerificationResponse {
            return HomeTodayVerificationResponse(
                today = today,
                verifiedPromiseCount = todayVerifications.distinctBy { it.promiseId }.size,
                verificationCount = todayVerifications.size,
            )
        }
    }
}
