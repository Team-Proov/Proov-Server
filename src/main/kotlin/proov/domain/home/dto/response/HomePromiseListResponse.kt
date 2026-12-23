package proov.domain.home.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import proov.domain.promise.dto.projection.PromiseVerificationCountProjection
import proov.domain.verification.dto.projection.VerificationLocalDateProjection

// 홈의 내 공약 카드 목록과 캘린더에 쓰는 날짜별 인증 수다. 조회 기간에 기간이 걸치는 공약을 모두 담고, 인증 전과 완료는 카드마다 내려 앱이 탭을 나눈다.
class HomePromiseListResponse private constructor(
    val startDate: LocalDate,
    val endDate: LocalDate,

    @field:Schema(description = "시작일부터 종료일까지 날짜순으로 하루도 빠지지 않는 날짜별 인증 수. 인증이 없는 날은 0")
    val days: List<DayItem>,

    @field:Schema(description = "조회 기간에 기간이 걸치는 내 공약 전체. 공약을 만든 순서의 내림차순(최근에 만든 공약이 먼저)")
    val promises: List<PromiseItem>,
) {
    companion object {
        fun from(
            period: ClosedRange<LocalDate>,
            periodPromises: List<PromiseVerificationCountProjection>,
            periodVerifications: List<VerificationLocalDateProjection>,
        ): HomePromiseListResponse {
            val countsByPromise = periodVerifications.groupingBy { it.promiseId }.eachCount()

            // 카드와 같은 인증을 날짜별로 세므로 날짜별 인증 수의 합은 카드 인증 수의 합과 같다.
            val countsByDate = periodVerifications.groupingBy { it.authorLocalDate }.eachCount()
            val days = period.start.datesUntil(period.endInclusive.plusDays(1))
                .map { date ->
                    val verificationCount = countsByDate[date] ?: 0
                    DayItem.of(date, verificationCount)
                }
                .toList()
            val promises = periodPromises.map { PromiseItem.from(it, period, countsByPromise[it.promise.id] ?: 0) }

            return HomePromiseListResponse(period.start, period.endInclusive, days, promises)
        }
    }

    // 캘린더의 하루 한 칸이다.
    class DayItem private constructor(
        val date: LocalDate,

        @field:Schema(description = "그날 올린 인증 수. 한 공약에 두 번 올리면 2")
        val verificationCount: Int,
    ) {
        companion object {
            fun of(
                date: LocalDate,
                verificationCount: Int,
            ): DayItem {
                return DayItem(date, verificationCount)
            }
        }
    }

    // 홈의 내 공약 카드 한 장이다. 앱은 isCompleted로 전체, 인증 전, 완료 탭을 나누고 탭 제목의 개수는 목록에서 센다.
    class PromiseItem private constructor(
        val promiseId: String,
        val promiseTitle: String,
        val groupId: String,
        val groupName: String,
        val weeklyTargetDays: Int,
        val dailyTargetCount: Int,

        @field:Schema(description = "조회 기간에 이 공약에 올린 인증 수")
        val verificationCount: Int,

        @field:Schema(description = "조회 기간에 채워야 하는 인증 수. 하루 목표 횟수 × 조회 기간과 공약 기간이 겹치는 날짜 수")
        val targetCount: Int,

        @field:Schema(description = "누적 인증 수 / 전체 목표 수를 반올림한 정수 백분율. 최대 100. 누적 인증 수는 하루는 하루 목표 횟수까지, 한 주(월~일)는 그 주 목표까지만 센다")
        val achievementRate: Int,

        @field:Schema(description = "조회 기간의 인증 수가 그 기간의 목표 수 이상인지 여부. false면 인증 전, true면 완료 탭에 표시")
        val isCompleted: Boolean,
    ) {
        companion object {
            fun from(
                homePromise: PromiseVerificationCountProjection,
                period: ClosedRange<LocalDate>,
                verificationCount: Int,
            ): PromiseItem {
                val promise = homePromise.promise

                // 하루만 조회하면 그날 하루 목표를 모두 채워야 완료다. 하루 두 번 목표에서 한 번만 인증했다면 인증 전이다.
                // 여러 날을 조회하면 공약 기간과 겹치는 날마다의 목표를 합쳐 비교한다.
                val overlapStart = maxOf(period.start, promise.startsOn)
                val overlapEnd = minOf(period.endInclusive, promise.endsOn)
                val overlapDays = ChronoUnit.DAYS.between(overlapStart, overlapEnd) + 1
                val targetCount = (promise.dailyTargetCount * overlapDays).toInt()

                return PromiseItem(
                    promiseId = promise.id,
                    promiseTitle = promise.title,
                    groupId = homePromise.groupId,
                    groupName = homePromise.groupName,
                    weeklyTargetDays = promise.weeklyTargetDays,
                    dailyTargetCount = promise.dailyTargetCount,
                    verificationCount = verificationCount,
                    targetCount = targetCount,
                    achievementRate = homePromise.achievementRate(),
                    isCompleted = verificationCount >= targetCount,
                )
            }
        }
    }
}
