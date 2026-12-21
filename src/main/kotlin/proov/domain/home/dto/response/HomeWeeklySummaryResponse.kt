package proov.domain.home.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.home.dto.projection.HomePromiseProjection
import proov.domain.home.dto.projection.HomeVerificationProjection
import java.time.LocalDate
import kotlin.math.roundToInt

// 홈 상단의 오늘 인증 수, 주간 평균 달성률과 캘린더를 담는다. 날짜와 집계는 모두 회원 시간대 기준이다.
class HomeWeeklySummaryResponse private constructor(
    @field:Schema(description = "회원 시간대 기준 오늘 날짜")
    val today: LocalDate,

    @field:Schema(description = "오늘 올린 인증 수. 한 공약에 두 번 올리면 2")
    val todayVerificationCount: Int,

    @field:Schema(description = "이번 주(월요일~일요일)에 기간이 걸치는 내 공약들의 달성률 평균. 반올림한 정수이며 대상 공약이 없으면 0")
    val weeklyAverageAchievementRate: Int,

    @field:Schema(description = "이번 주 월요일부터 일요일까지 고정 순서의 일곱 칸")
    val calendar: List<CalendarDay>,
) {
    companion object {
        fun from(
            today: LocalDate,
            thisWeek: ClosedRange<LocalDate>,
            weeklyPromises: List<HomePromiseProjection>,
            weeklyVerifications: List<HomeVerificationProjection>,
        ): HomeWeeklySummaryResponse {
            // 한 번 읽은 주간 인증으로 오늘 인증 수와 캘린더를 함께 만든다.
            val verificationsByDate = weeklyVerifications.groupBy { it.authorLocalDate }
            val calendar = thisWeek.start.datesUntil(thisWeek.endInclusive.plusDays(1)).map { date ->
                CalendarDay.of(date, verificationsByDate[date].orEmpty(), weeklyPromises)
            }.toList()
            val averageRate = if (weeklyPromises.isEmpty()) 0 else weeklyPromises.map(HomePromiseProjection::achievementRate).average().roundToInt()

            return HomeWeeklySummaryResponse(
                today = today,
                todayVerificationCount = verificationsByDate[today].orEmpty().size,
                weeklyAverageAchievementRate = averageRate,
                calendar = calendar,
            )
        }
    }

    // 주간 캘린더의 하루 한 칸이다. 색상 단계는 서버가 정하지 않고 앱이 아래 세 값으로 계산한다.
    class CalendarDay private constructor(
        val date: LocalDate,

        @field:Schema(description = "그날 올린 인증 수. 한 공약에 두 번 올리면 2")
        val verificationCount: Int,

        @field:Schema(description = "그날 한 번 이상 인증한 공약 수")
        val verifiedPromiseCount: Int,

        @field:Schema(description = "그날이 공약 기간에 포함된 내 공약 수")
        val ongoingPromiseCount: Int,
    ) {
        companion object {
            fun of(
                date: LocalDate,
                verifications: List<HomeVerificationProjection>,
                weeklyPromises: List<HomePromiseProjection>,
            ): CalendarDay {
                return CalendarDay(
                    date = date,
                    verificationCount = verifications.size,
                    verifiedPromiseCount = verifications.distinctBy { it.promiseId }.size,
                    ongoingPromiseCount = weeklyPromises.count { it.isOngoingOn(date) },
                )
            }
        }
    }
}
