package proov.domain.home.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.promise.dto.PromiseProgress
import proov.domain.promise.dto.projection.PromiseWithGroupProjection
import java.time.LocalDate

// 조회 기간에 인증해야 하거나 인증을 마친 내 공약 카드 목록이다. 인증 전과 완료를 카드마다 내려 앱이 탭을 나눈다.
class HomePromiseListResponse private constructor(
    val startDate: LocalDate,
    val endDate: LocalDate,

    @field:Schema(description = "조회 기간에 인증해야 하거나 인증을 마친 내 공약 전체. 그 주의 목표를 이미 채워 조회 기간에 인증하지 않아도 되는 공약은 제외. 공약을 만든 순서의 내림차순(최근에 만든 공약이 먼저)")
    val promises: List<PromiseCard>,
) {
    companion object {
        fun of(
            startDate: LocalDate,
            endDate: LocalDate,
            promisesWithGroup: List<PromiseWithGroupProjection>,
            promiseProgresses: List<PromiseProgress>,
        ): HomePromiseListResponse {
            val progressByPromiseId = promiseProgresses.associateBy { it.promise.id }
            val promiseCards = promisesWithGroup.mapNotNull { promiseWithGroup ->
                val promiseProgress = progressByPromiseId.getValue(promiseWithGroup.promise.id)

                // 홈 캘린더의 날짜별 공약 수와 같은 기준으로 뺀다.
                if (promiseProgress.hasPendingOrCompletedDayBetween(startDate, endDate)) {
                    PromiseCard.of(startDate, endDate, promiseWithGroup, promiseProgress)
                } else {
                    null
                }
            }

            return HomePromiseListResponse(startDate, endDate, promiseCards)
        }
    }

    // 공약 카드 한 장이다. 앱은 isCompleted로 전체, 인증 전, 완료 탭을 나누고 탭 제목의 개수는 목록에서 센다.
    class PromiseCard private constructor(
        val promiseId: String,
        val promiseTitle: String,
        val groupId: String,
        val groupName: String,
        val weeklyTargetDays: Int,
        val dailyTargetCount: Int,

        @field:Schema(description = "조회 기간에 이 공약에 올린 인증 수")
        val verificationCount: Long,

        @field:Schema(description = "조회 기간에 채워야 하는 인증 수. 하루를 조회하면 하루 목표 횟수, 월요일부터 일요일까지 조회하면 주간 목표 일수 × 하루 목표 횟수")
        val targetCount: Long,

        @field:Schema(description = "공약 전체 목표 대비 조회 종료일까지의 누적 달성률(반올림한 정수). 최대 100. 하루는 하루 목표 횟수까지, 한 주(월~일)는 그 주 목표까지만 센다")
        val achievementRate: Int,

        @field:Schema(description = "조회 기간의 목표를 채웠는지 여부. 하루는 하루 목표 횟수까지, 한 주(월~일)는 그 주 목표까지만 센다. false면 인증 전, true면 완료 탭에 표시")
        val isCompleted: Boolean,
    ) {
        companion object {
            fun of(
                startDate: LocalDate,
                endDate: LocalDate,
                promiseWithGroup: PromiseWithGroupProjection,
                promiseProgress: PromiseProgress,
            ): PromiseCard {
                val promise = promiseWithGroup.promise

                return PromiseCard(
                    promiseId = promise.id,
                    promiseTitle = promise.title,
                    groupId = promiseWithGroup.groupId,
                    groupName = promiseWithGroup.groupName,
                    weeklyTargetDays = promise.weeklyTargetDays,
                    dailyTargetCount = promise.dailyTargetCount,
                    verificationCount = promiseProgress.verificationCountBetween(startDate, endDate),
                    targetCount = promiseProgress.targetCountBetween(startDate, endDate),
                    achievementRate = promiseProgress.achievementRate(),
                    isCompleted = promiseProgress.isTargetMetBetween(startDate, endDate),
                )
            }
        }
    }
}
