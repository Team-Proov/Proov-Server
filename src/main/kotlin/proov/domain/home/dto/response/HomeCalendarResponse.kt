package proov.domain.home.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.home.dto.DailyAchievementResult
import proov.domain.promise.dto.PromiseAchievementResult
import java.time.LocalDate

// 홈 캘린더의 날짜별 달성률이다. 앱은 이 값으로 날짜 아래 색을 정한다.
class HomeCalendarResponse private constructor(
    @field:Schema(description = "회원 시간대 기준 가입일. 조회 기간과 관계없이 같은 값이며, 앱은 이 날짜가 속한 주까지만 과거로 이동한다")
    val joinedDate: LocalDate,

    @field:Schema(description = "시작일부터 종료일까지 하루도 빠지지 않는 날짜순 목록")
    val days: List<DailyAchievementResult>,
) {
    companion object {
        fun of(
            joinedDate: LocalDate,
            startDate: LocalDate,
            endDate: LocalDate,
            promiseAchievements: List<PromiseAchievementResult>,
        ): HomeCalendarResponse {
            val days = startDate.datesUntil(endDate.plusDays(1))
                .map { date -> DailyAchievementResult.of(date, promiseAchievements) }
                .toList()

            return HomeCalendarResponse(joinedDate, days)
        }
    }
}
