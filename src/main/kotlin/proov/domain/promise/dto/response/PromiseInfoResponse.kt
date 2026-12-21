package proov.domain.promise.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.promise.dto.PromiseVerificationStatistics
import proov.domain.promise.dto.projection.PromiseDetailProjection
import proov.domain.promise.entity.Promise
import proov.domain.promise.enums.VerificationMethod
import java.time.LocalDate

// 공약 상세 화면의 상세 정보 탭이다. 현재 상태와 인증 주기, 공약 기간, 인증 방식, 남은 수정 횟수를 담는다.
class PromiseInfoResponse private constructor(
    val promiseId: String,
    val ownerNickname: String,
    val verificationMethods: Set<VerificationMethod>,
    val startsOn: LocalDate,
    val endsOn: LocalDate,
    val weeklyTargetDays: Int,
    val dailyTargetCount: Int,
    val revisionCount: Int,
    val remainingRevisionCount: Int,

    @field:Schema(description = "공약 작성자의 시간대 날짜 기준 오늘 남긴 인증 수. dailyTargetCount와 함께 인증 완료 화면에 쓴다")
    val todayVerificationCount: Long,

    @field:Schema(description = "작성자 시간대 기준 이번 주(월요일부터)에 하루 목표 횟수를 채운 일수. \"주 N일 중 M일 달성\"의 M이며 N은 weeklyTargetDays")
    val thisWeekAchievedDays: Int,
) {
    companion object {
        fun from(
            promiseDetail: PromiseDetailProjection,
            verificationStatistics: PromiseVerificationStatistics,
        ): PromiseInfoResponse {
            val promise = promiseDetail.promise

            return PromiseInfoResponse(
                promiseId = promise.id,
                ownerNickname = promiseDetail.ownerNickname,
                verificationMethods = promise.verificationMethods.toSet(),
                startsOn = promise.startsOn,
                endsOn = promise.endsOn,
                weeklyTargetDays = promise.weeklyTargetDays,
                dailyTargetCount = promise.dailyTargetCount,
                revisionCount = promise.revisionCount,
                remainingRevisionCount = Promise.MAX_REVISIONS - promise.revisionCount,
                todayVerificationCount = verificationStatistics.todayVerificationCount,
                thisWeekAchievedDays = verificationStatistics.thisWeekAchievedDays,
            )
        }
    }
}
