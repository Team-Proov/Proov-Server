package proov.domain.home.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.promise.dto.PromiseProgress
import java.time.LocalDate
import kotlin.math.roundToInt

// 조회 기간의 평균 달성률과 날짜별 공약 수다. 앱은 한 주씩 기간을 옮겨 가며 주간 캘린더를 그린다.
class HomePeriodAchievementResponse private constructor(
    val startDate: LocalDate,
    val endDate: LocalDate,

    @field:Schema(description = "조회 기간에 하루라도 진행하는 내 공약 수")
    val promiseCount: Int,

    @field:Schema(description = "그 공약들의 조회 기간 달성률 평균(반올림한 정수). 공약마다 조회 기간의 목표 대비 조회 기간의 인증으로 계산하며 공약이 없으면 0")
    val averageAchievementRate: Int,

    @field:Schema(description = "시작일부터 종료일까지 하루도 빠지지 않는 날짜순 공약 수")
    val days: List<DailyPromiseCount>,
) {
    companion object {
        fun of(
            startDate: LocalDate,
            endDate: LocalDate,
            promiseProgresses: List<PromiseProgress>,
        ): HomePeriodAchievementResponse {
            val dailyPromiseCounts = startDate.datesUntil(endDate.plusDays(1))
                .map { date -> DailyPromiseCount.of(date, promiseProgresses) }
                .toList()

            return HomePeriodAchievementResponse(
                startDate = startDate,
                endDate = endDate,
                promiseCount = promiseProgresses.size,
                averageAchievementRate = averageAchievementRate(startDate, endDate, promiseProgresses),
                days = dailyPromiseCounts,
            )
        }

        private fun averageAchievementRate(
            startDate: LocalDate,
            endDate: LocalDate,
            promiseProgresses: List<PromiseProgress>,
        ): Int {
            if (promiseProgresses.isEmpty()) {
                return 0
            }

            return promiseProgresses.map { it.achievementRateBetween(startDate, endDate) }.average().roundToInt()
        }
    }

    // 하루의 공약을 인증 전과 완료로 나눈 수다. 그 주의 목표를 이미 채워 그날 인증하지 않아도 되는 공약은 어느 쪽에도 세지 않는다.
    class DailyPromiseCount private constructor(
        val date: LocalDate,

        @field:Schema(description = "그날 인증해야 하거나 인증을 마친 공약 수. 인증 전과 완료를 더한 값이며 0일 수 있음")
        val totalPromiseCount: Int,

        @field:Schema(description = "그날 인증해야 하는데 하루 목표 횟수를 아직 채우지 못한 공약 수. 그 주의 목표를 전날까지 채운 공약은 세지 않음")
        val pendingPromiseCount: Int,

        @field:Schema(description = "그날 하루 목표 횟수를 채운 공약 수")
        val completedPromiseCount: Int,
    ) {
        companion object {
            fun of(
                date: LocalDate,
                promiseProgresses: List<PromiseProgress>,
            ): DailyPromiseCount {
                val pendingPromiseCount = promiseProgresses.count { it.isPendingOn(date) }
                val completedPromiseCount = promiseProgresses.count { it.isDailyTargetMetOn(date) }

                return DailyPromiseCount(
                    date = date,
                    totalPromiseCount = pendingPromiseCount + completedPromiseCount,
                    pendingPromiseCount = pendingPromiseCount,
                    completedPromiseCount = completedPromiseCount,
                )
            }
        }
    }
}
