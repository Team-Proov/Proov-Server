package proov.domain.promise.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.promise.dto.PromiseAchievementResult
import proov.domain.promise.dto.projection.PromiseDailyVerificationCountProjection
import proov.domain.promise.dto.projection.PromiseSummaryProjection
import proov.domain.promise.entity.Promise
import proov.domain.verification.policy.VerificationStreakPolicy
import java.time.LocalDate

// 공약 상세 화면 위쪽 카드다. 진행 중인 공약은 달성 현황을, 종료된 공약은 종료일을 보여 준다.
class PromiseSummaryResponse private constructor(
    val promiseTitle: String,
    val groupId: String,
    val groupName: String,

    @field:Schema(description = "요청한 회원이 공약 작성자인지 여부. 화면 우상단 메뉴(수정·삭제)를 보일지 정하는 값")
    val isMine: Boolean,

    @field:Schema(description = "공약 종료일. 종료된 공약 카드의 \"n월 n일에 종료됐어요.\"에 쓰는 값")
    val endsOn: LocalDate,

    @field:Schema(description = "작성자 시간대의 오늘이 종료일(endsOn)을 지났는지 여부. 종료일 당일은 false")
    val isEnded: Boolean,

    @field:Schema(description = "진행 중인 공약의 달성 현황. 종료된 공약은 카드에 표시하지 않아 null")
    val progress: PromiseProgressResponse?,

    @field:Schema(description = "공약 설정 바텀시트의 [공약 수정] 버튼에 보이는 남은 수정 횟수(최대 3회). 작성자가 아니면 null")
    val remainingRevisionCount: Int?,
) {
    companion object {
        fun of(
            promiseSummary: PromiseSummaryProjection,
            progress: PromiseProgressResponse?,
            viewerUserId: String,
        ): PromiseSummaryResponse {
            val promise = promiseSummary.promise
            val isMine = promiseSummary.authorUserId == viewerUserId

            return PromiseSummaryResponse(
                promiseTitle = promise.title,
                groupId = promiseSummary.groupId,
                groupName = promiseSummary.groupName,
                isMine = isMine,
                endsOn = promise.endsOn,
                isEnded = progress == null,
                progress = progress,
                remainingRevisionCount = if (isMine) {
                    Promise.MAX_REVISIONS - promise.revisionCount
                } else {
                    null
                },
            )
        }
    }

    class PromiseProgressResponse private constructor(
        @field:Schema(description = "공약 전체 기간의 목표 대비 달성률(%). 하루 목표와 주간 목표를 넘긴 인증은 세지 않음. 최대 100. 종료된 모임이면 null")
        val achievementRate: Int?,

        @field:Schema(description = "공약에 남긴 전체 인증 횟수")
        val verificationCount: Long,

        @field:Schema(description = "작성자 시간대 기준 오늘 또는 어제까지 이어진 연속 인증 일수")
        val currentStreakDays: Int,

        @field:Schema(description = "공약 전체 기간의 목표 인증 횟수")
        val targetVerificationCount: Long,
    ) {
        companion object {
            fun of(
                promiseSummary: PromiseSummaryProjection,
                dailyVerificationCounts: List<PromiseDailyVerificationCountProjection>,
                todayInAuthorTimeZone: LocalDate,
            ): PromiseProgressResponse {
                val promise = promiseSummary.promise

                // 종료된 모임은 인증과 응원 기록만 보여 주고 달성률은 제공하지 않는다.
                val achievementRate = if (promiseSummary.groupEndedAt == null) {
                    PromiseAchievementResult.of(promise, dailyVerificationCounts)
                        .achievementRateBetween(promise.startsOn, promise.endsOn)
                } else {
                    null
                }

                return PromiseProgressResponse(
                    achievementRate = achievementRate,
                    verificationCount = dailyVerificationCounts.sumOf { it.verificationCount },
                    currentStreakDays = VerificationStreakPolicy.currentStreakDays(
                        dailyVerificationCounts.map { it.authorLocalDate },
                        todayInAuthorTimeZone,
                    ),
                    targetVerificationCount = Promise.targetVerificationCount(
                        promise.startsOn,
                        promise.endsOn,
                        promise.weeklyTargetDays,
                        promise.dailyTargetCount,
                    ),
                )
            }
        }
    }
}
