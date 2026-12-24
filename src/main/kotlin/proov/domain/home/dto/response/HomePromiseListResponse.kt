package proov.domain.home.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.promise.dto.PromiseProgress
import proov.domain.promise.dto.projection.PromiseWithGroupProjection
import java.time.LocalDate

// 조회 기간에 진행하는 내 공약 카드 목록이다. 인증 전과 완료를 카드마다 내려 앱이 탭을 나눈다.
class HomePromiseListResponse private constructor(
    val startDate: LocalDate,
    val endDate: LocalDate,

    @field:Schema(description = "조회 기간에 하루라도 진행하는 내 공약 전체. 공약을 만든 순서의 내림차순(최근에 만든 공약이 먼저)")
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
            val promiseCards = promisesWithGroup.map { promiseWithGroup ->
                val promiseProgress = progressByPromiseId.getValue(promiseWithGroup.promise.id)
                PromiseCard.of(startDate, endDate, promiseWithGroup, promiseProgress)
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

        @field:Schema(description = "조회 기간에 채워야 하는 인증 수. 하루 목표 횟수 × 조회 기간과 공약 기간이 겹치는 날짜 수")
        val targetCount: Long,

        @field:Schema(description = "공약 전체 목표 대비 조회 종료일까지의 누적 달성률(반올림한 정수). 최대 100. 하루는 하루 목표 횟수까지, 한 주(월~일)는 그 주 목표까지만 센다")
        val achievementRate: Int,

        @field:Schema(description = "조회 기간의 인증 수가 그 기간의 목표 수 이상인지 여부. false면 인증 전, true면 완료 탭에 표시")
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
                val verificationCount = promiseProgress.verificationCountBetween(startDate, endDate)
                val targetCount = promiseProgress.targetCountBetween(startDate, endDate)

                return PromiseCard(
                    promiseId = promise.id,
                    promiseTitle = promise.title,
                    groupId = promiseWithGroup.groupId,
                    groupName = promiseWithGroup.groupName,
                    weeklyTargetDays = promise.weeklyTargetDays,
                    dailyTargetCount = promise.dailyTargetCount,
                    verificationCount = verificationCount,
                    targetCount = targetCount,
                    achievementRate = promiseProgress.achievementRate(),
                    isCompleted = verificationCount >= targetCount,
                )
            }
        }
    }
}
