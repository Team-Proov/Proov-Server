package proov.domain.promise.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.promise.dto.projection.PromiseDailyVerificationCountProjection
import proov.domain.promise.entity.Promise
import proov.domain.promise.enums.VerificationMethod
import java.time.LocalDate

// 공약 상세 화면의 상세 정보 탭이다. 작성자 본인만 조회하며 현재 상태와 인증 주기, 공약 기간, 인증 방식을 담는다.
class PromiseDetailResponse private constructor(
    val verificationMethods: Set<VerificationMethod>,
    val startsOn: LocalDate,
    val endsOn: LocalDate,
    val weeklyTargetDays: Int,
    val dailyTargetCount: Int,

    @field:Schema(description = "작성자 시간대 기준 이번 주(월~일)에 하루 목표 횟수를 채운 일수. weeklyTargetDays를 넘지 않음. \"주 N일 중 M일 달성\"의 M이며 N은 weeklyTargetDays")
    val thisWeekAchievedDays: Int,

    @field:Schema(description = "작성자 시간대 기준 오늘 이 공약에 남긴 인증 수. 인증 입력 화면의 \"오늘 N번 중 M번 인증\"의 M이며 N은 dailyTargetCount")
    val todayVerificationCount: Long,
) {
    companion object {
        fun of(
            promise: Promise,
            dailyVerificationCounts: List<PromiseDailyVerificationCountProjection>,
            todayInAuthorTimeZone: LocalDate,
        ): PromiseDetailResponse {
            // 하루 목표 횟수를 모두 채운 날만 달성한 날로 센다.
            val achievedDays = dailyVerificationCounts.count { it.verificationCount >= promise.dailyTargetCount }
            val todayVerificationCount = dailyVerificationCounts.find { it.authorLocalDate == todayInAuthorTimeZone }?.verificationCount ?: 0L

            return PromiseDetailResponse(
                verificationMethods = promise.verificationMethods.toSet(),
                startsOn = promise.startsOn,
                endsOn = promise.endsOn,
                weeklyTargetDays = promise.weeklyTargetDays,
                dailyTargetCount = promise.dailyTargetCount,

                // 주간 목표보다 많이 채워도 화면에 "주 3일 중 4일 달성"처럼 나오지 않게 목표 일수까지만 센다.
                thisWeekAchievedDays = minOf(achievedDays, promise.weeklyTargetDays),
                todayVerificationCount = todayVerificationCount,
            )
        }
    }
}
