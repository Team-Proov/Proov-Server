package proov.domain.promise.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.promise.dto.PromiseAchievementResult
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
            promiseAchievementInThisWeek: PromiseAchievementResult,
            todayInAuthorTimeZone: LocalDate,
        ): PromiseDetailResponse {
            return PromiseDetailResponse(
                verificationMethods = promise.verificationMethods.toSet(),
                startsOn = promise.startsOn,
                endsOn = promise.endsOn,
                weeklyTargetDays = promise.weeklyTargetDays,
                dailyTargetCount = promise.dailyTargetCount,
                thisWeekAchievedDays = promiseAchievementInThisWeek.weeklyAchievedDays(),
                todayVerificationCount = promiseAchievementInThisWeek.verificationCountOn(todayInAuthorTimeZone),
            )
        }
    }
}
