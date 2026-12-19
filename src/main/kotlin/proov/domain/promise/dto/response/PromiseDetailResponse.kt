package proov.domain.promise.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.promise.dto.projection.PromiseDetailProjection
import proov.domain.promise.dto.PromiseVerificationStatistics
import proov.domain.promise.entity.Promise
import proov.domain.promise.enums.VerificationMethod
import java.time.LocalDate

class PromiseDetailResponse private constructor(
    val promiseId: String,
    val groupId: String,
    val groupName: String,
    val ownerNickname: String,

    @field:Schema(description = "요청한 회원이 공약 작성자인지 여부")
    val isMine: Boolean,

    val promiseTitle: String,
    val verificationMethods: Set<VerificationMethod>,
    val startsOn: LocalDate,
    val endsOn: LocalDate,
    val weeklyTargetDays: Int,
    val dailyTargetCount: Int,
    val revisionCount: Int,
    val remainingRevisionCount: Int,

    @field:Schema(description = "설정 변경 전 기록까지 포함한 누적 인증 횟수")
    val verificationCount: Long,

    val targetVerificationCount: Long,

    @field:Schema(description = "공약 작성자의 시간대 날짜 기준 오늘 남긴 인증 수. dailyTargetCount와 함께 인증 완료 화면에 쓴다")
    val todayVerificationCount: Long,

    @field:Schema(description = "누적 인증 수 / 전체 목표 수를 반올림한 정수 백분율. 최대 100")
    val achievementRate: Int,

    @field:Schema(description = "공약 작성자의 시간대 날짜 기준 오늘 또는 어제까지 이어진 연속 인증 일수")
    val currentStreakDays: Int,

    @field:Schema(description = "작성자 시간대 기준 이번 주(월요일부터)에 하루 목표 횟수를 채운 일수. weeklyTargetDays와 함께 쓴다")
    val thisWeekAchievedDays: Int,
) {
    companion object {
        fun from(
            promiseDetail: PromiseDetailProjection,
            verificationStatistics: PromiseVerificationStatistics,
            viewerUserId: String,
        ): PromiseDetailResponse {
            val promise = promiseDetail.promise
            val targetVerificationCount = promise.targetVerificationCount()

            return PromiseDetailResponse(
                promiseId = promise.id,
                groupId = promiseDetail.groupId,
                groupName = promiseDetail.groupName,
                ownerNickname = promiseDetail.ownerNickname,
                isMine = promiseDetail.authorUserId == viewerUserId,
                promiseTitle = promise.title,
                verificationMethods = promise.verificationMethods.toSet(),
                startsOn = promise.startsOn,
                endsOn = promise.endsOn,
                weeklyTargetDays = promise.weeklyTargetDays,
                dailyTargetCount = promise.dailyTargetCount,
                revisionCount = promise.revisionCount,
                remainingRevisionCount = Promise.MAX_REVISIONS - promise.revisionCount,
                verificationCount = verificationStatistics.verificationCount,
                targetVerificationCount = targetVerificationCount,
                todayVerificationCount = verificationStatistics.todayVerificationCount,
                achievementRate = Promise.achievementRate(verificationStatistics.verificationCount, targetVerificationCount),
                currentStreakDays = verificationStatistics.currentStreakDays,
                thisWeekAchievedDays = verificationStatistics.thisWeekAchievedDays,
            )
        }
    }
}
