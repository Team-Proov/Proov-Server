package proov.domain.home.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import java.time.LocalDate
import kotlin.math.roundToInt
import proov.domain.promise.dto.projection.PromiseVerificationCountProjection

// 한 주(월요일~일요일)에 기간이 걸치는 내 공약들의 평균 달성률이다.
class HomeWeeklyAchievementResponse private constructor(
    @field:Schema(description = "조회한 주의 월요일")
    val weekStartsOn: LocalDate,

    @field:Schema(description = "조회한 주의 일요일")
    val weekEndsOn: LocalDate,

    @field:Schema(description = "그 주에 기간이 걸치는 내 공약 수")
    val promiseCount: Int,

    @field:Schema(description = "그 공약들의 달성률 평균. 반올림한 정수이며 대상 공약이 없으면 0. 각 달성률은 조회 시점의 누적 인증으로 계산하되 하루는 하루 목표 횟수까지, 한 주(월~일)는 그 주 목표까지만 센다")
    val averageAchievementRate: Int,
) {
    companion object {
        fun from(
            week: ClosedRange<LocalDate>,
            weeklyPromises: List<PromiseVerificationCountProjection>,
        ): HomeWeeklyAchievementResponse {
            val averageRate = if (weeklyPromises.isEmpty()) 0 else weeklyPromises.map(PromiseVerificationCountProjection::achievementRate).average().roundToInt()

            return HomeWeeklyAchievementResponse(week.start, week.endInclusive, weeklyPromises.size, averageRate)
        }
    }
}
