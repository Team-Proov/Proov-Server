package proov.domain.home.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.promise.dto.PromiseProgress
import java.time.LocalDate

// 홈 상단에 보이는 오늘 날짜와 오늘 인증한 공약 수다. 날짜는 회원 시간대 기준이다.
class HomeTodayVerificationResponse private constructor(
    @field:Schema(description = "회원 시간대 기준 오늘 날짜")
    val today: LocalDate,

    @field:Schema(description = "오늘 하루 목표 횟수를 모두 채운 공약 수. 오늘을 조회한 홈 완료 탭의 개수와 같다")
    val verifiedPromiseCount: Int,
) {
    companion object {
        fun of(
            today: LocalDate,
            promiseProgresses: List<PromiseProgress>,
        ): HomeTodayVerificationResponse {
            // 하루 세 번이 목표면 세 번을 모두 인증해야 한 개로 센다.
            val verifiedPromiseCount = promiseProgresses.count { it.isDailyTargetMetOn(today) }

            return HomeTodayVerificationResponse(today, verifiedPromiseCount)
        }
    }
}
