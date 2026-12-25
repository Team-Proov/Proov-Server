package proov.domain.promise.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.promise.dto.PromiseVerificationStatistics
import proov.domain.promise.dto.projection.PromiseDetailProjection
import proov.domain.promise.entity.Promise
import java.time.LocalDate

// 공약 상세 화면 위쪽 카드다. 진행 중인 공약은 달성률과 인증 지표를, 종료된 공약은 종료일과 종료 표시를 보여 준다.
class PromiseSummaryResponse private constructor(
    val promiseId: String,
    val promiseTitle: String,
    val groupId: String,
    val groupName: String,

    @field:Schema(description = "요청한 회원이 공약 작성자인지 여부. 화면 우상단 메뉴(수정·삭제)를 보일지 정하는 값")
    val isMine: Boolean,

    @field:Schema(description = "공약 종료일. 종료된 공약 카드의 \"n월 n일에 종료됐어요.\"에 쓰는 값")
    val endsOn: LocalDate,

    @field:Schema(description = "공약 작성자의 시간대 날짜 기준 오늘이 종료일(endsOn)을 지났는지 여부. 종료일 당일은 false")
    val isEnded: Boolean,

    @field:Schema(description = "설정 변경 전 기록까지 포함한 누적 인증 횟수")
    val verificationCount: Long,

    @field:Schema(description = "공약 전체 기간의 목표 인증 수")
    val targetVerificationCount: Long,

    @field:Schema(description = "달성률에 넣는 인증 수 / 전체 목표 수를 반올림한 정수 백분율. 하루는 하루 목표 횟수까지, 한 주(월~일)는 그 주 목표까지만 세므로 verificationCount보다 적게 셀 수 있다. 최대 100")
    val achievementRate: Int,

    @field:Schema(description = "공약 작성자의 시간대 날짜 기준 오늘 또는 어제까지 이어진 연속 인증 일수")
    val currentStreakDays: Int,

    @field:Schema(description = "공약 설정 바텀시트의 [공약 수정] 버튼에 보이는 남은 수정 횟수(최대 3회). 작성자 본인에게만 내려가고 다른 참여자에게는 null")
    val remainingRevisionCount: Int?,
) {
    companion object {
        fun from(
            promiseDetail: PromiseDetailProjection,
            verificationStatistics: PromiseVerificationStatistics,
            viewerUserId: String,
        ): PromiseSummaryResponse {
            val promise = promiseDetail.promise
            val isMine = promiseDetail.authorUserId == viewerUserId

            // 남은 수정 횟수는 공약을 수정할 수 있는 작성자에게만 보여 준다.
            val remainingRevisionCount = if (isMine) {
                Promise.MAX_REVISIONS - promise.revisionCount
            } else {
                null
            }

            return PromiseSummaryResponse(
                promiseId = promise.id,
                promiseTitle = promise.title,
                groupId = promiseDetail.groupId,
                groupName = promiseDetail.groupName,
                isMine = isMine,
                endsOn = promise.endsOn,
                isEnded = verificationStatistics.isPromiseEnded(),
                verificationCount = verificationStatistics.verificationCount(),
                targetVerificationCount = promise.currentTargetVerificationCount(),
                achievementRate = verificationStatistics.achievementRate(),
                currentStreakDays = verificationStatistics.currentStreakDays(),
                remainingRevisionCount = remainingRevisionCount,
            )
        }
    }
}
