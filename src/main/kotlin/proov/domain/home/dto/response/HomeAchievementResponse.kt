package proov.domain.home.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.promise.dto.PromiseVerificationHistory
import java.time.LocalDate
import kotlin.math.roundToInt

// 조회 기간의 평균 달성률과 날짜별 공약 현황이다. 앱은 한 주씩 기간을 옮겨 가며 주간 캘린더를 그린다.
class HomeAchievementResponse private constructor(
    val startDate: LocalDate,
    val endDate: LocalDate,

    @field:Schema(description = "조회 기간에 하루라도 진행하는 내 공약 수")
    val promiseCount: Int,

    @field:Schema(description = "그 공약들의 달성률 평균(반올림한 정수). 종료일까지의 누적 인증으로 계산하며 공약이 없으면 0")
    val averageAchievementRate: Int,

    @field:Schema(description = "시작일부터 종료일까지 하루도 빠지지 않는 날짜순 현황")
    val days: List<DayItem>,
) {
    companion object {
        fun from(
            period: ClosedRange<LocalDate>,
            histories: List<PromiseVerificationHistory>,
        ): HomeAchievementResponse {
            val averageAchievementRate = if (histories.isEmpty()) {
                0
            } else {
                histories.map { it.achievementRate() }.average().roundToInt()
            }
            val days = period.start.datesUntil(period.endInclusive.plusDays(1))
                .map { DayItem.from(it, histories) }
                .toList()

            return HomeAchievementResponse(
                startDate = period.start,
                endDate = period.endInclusive,
                promiseCount = histories.size,
                averageAchievementRate = averageAchievementRate,
                days = days,
            )
        }
    }

    // 캘린더의 하루 한 칸이다.
    class DayItem private constructor(
        val date: LocalDate,

        @field:Schema(description = "그날 진행하는 공약 수")
        val totalPromiseCount: Int,

        @field:Schema(description = "그날 하루 목표 횟수를 아직 채우지 못한 공약 수")
        val pendingPromiseCount: Int,

        @field:Schema(description = "그날 하루 목표 횟수를 채운 공약 수")
        val completedPromiseCount: Int,
    ) {
        companion object {
            fun from(
                date: LocalDate,
                histories: List<PromiseVerificationHistory>,
            ): DayItem {
                val (completed, pending) = histories.filter { it.isOngoingOn(date) }
                    .partition { it.isCompletedOn(date) }

                return DayItem(
                    date = date,
                    totalPromiseCount = completed.size + pending.size,
                    pendingPromiseCount = pending.size,
                    completedPromiseCount = completed.size,
                )
            }
        }
    }
}
