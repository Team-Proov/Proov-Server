package proov.domain.home.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import java.time.LocalDate
import proov.domain.home.dto.projection.HomePromiseProjection
import proov.domain.home.dto.projection.HomeVerificationProjection

// 조회 기간의 날짜마다 그날 진행 중인 공약 수와 인증 전, 완료 수를 담는다. 색상 단계는 서버가 정하지 않고 앱이 이 값으로 계산한다.
class HomeCalendarResponse private constructor(
    val startDate: LocalDate,
    val endDate: LocalDate,

    @field:Schema(description = "시작일부터 종료일까지 날짜순으로 하루도 빠지지 않는 칸")
    val days: List<CalendarDay>,
) {
    companion object {
        fun from(
            period: ClosedRange<LocalDate>,
            promises: List<HomePromiseProjection>,
            verifications: List<HomeVerificationProjection>,
        ): HomeCalendarResponse {
            // 날짜와 공약마다 인증 수를 한 번만 세어 두고 하루 칸을 만들 때 꺼내 쓴다.
            val countsByDate = verifications.groupBy { it.authorLocalDate }
                .mapValues { (_, dayVerifications) -> dayVerifications.groupingBy { it.promiseId }.eachCount() }
            val days = period.start.datesUntil(period.endInclusive.plusDays(1)).map { date ->
                CalendarDay.of(date, promises.filter { it.isOngoingOn(date) }, countsByDate[date].orEmpty())
            }.toList()

            return HomeCalendarResponse(period.start, period.endInclusive, days)
        }
    }

    class CalendarDay private constructor(
        val date: LocalDate,

        @field:Schema(description = "그날이 공약 기간에 포함된 내 공약 수")
        val totalPromiseCount: Int,

        @field:Schema(description = "그날 인증 수가 하루 목표 횟수에 못 미친 공약 수. 전체에서 완료를 뺀 값")
        val pendingPromiseCount: Int,

        @field:Schema(description = "그날 인증 수가 하루 목표 횟수 이상인 공약 수")
        val completedPromiseCount: Int,
    ) {
        companion object {
            fun of(
                date: LocalDate,
                ongoingPromises: List<HomePromiseProjection>,
                verificationCountsByPromise: Map<String, Int>,
            ): CalendarDay {
                // 홈 공약 목록의 완료 탭과 같은 기준이다. 하루 목표를 모두 채워야 완료다.
                val completedCount = ongoingPromises.count {
                    (verificationCountsByPromise[it.promise.id] ?: 0) >= it.promise.dailyTargetCount
                }

                return CalendarDay(date, ongoingPromises.size, ongoingPromises.size - completedCount, completedCount)
            }
        }
    }
}
