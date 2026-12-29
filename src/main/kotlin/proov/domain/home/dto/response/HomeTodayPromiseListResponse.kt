package proov.domain.home.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.home.enums.HomeTodayPromiseStatus
import proov.domain.promise.dto.projection.TodayPromiseProjection

// 요청한 탭의 공약 카드와 전체, 인증 전, 완료 탭의 개수를 함께 반환한다.
class HomeTodayPromiseListResponse private constructor(
    val totalCount: Int,
    val pendingCount: Int,
    val completedCount: Int,

    @field:Schema(description = "요청한 상태에 해당하는 오늘의 공약 목록. 최근에 만든 공약부터 표시")
    val promises: List<TodayPromiseCardResponse>,
) {
    companion object {
        fun of(
            status: HomeTodayPromiseStatus?,
            todayPromises: List<TodayPromiseProjection>,
        ): HomeTodayPromiseListResponse {
            val (completedPromises, pendingPromises) = todayPromises.partition { it.isCompleted }
            val requestedPromises = when (status) {
                null -> todayPromises
                HomeTodayPromiseStatus.PENDING -> pendingPromises
                HomeTodayPromiseStatus.COMPLETED -> completedPromises
            }

            return HomeTodayPromiseListResponse(
                totalCount = todayPromises.size,
                pendingCount = pendingPromises.size,
                completedCount = completedPromises.size,
                promises = requestedPromises.map(TodayPromiseCardResponse::from),
            )
        }
    }

    // 완료 여부에 따라 카드의 그림이 달라진다.
    class TodayPromiseCardResponse private constructor(
        val promiseId: String,
        val promiseTitle: String,
        val groupId: String,
        val groupName: String,

        @field:Schema(description = "오늘 하루 목표 또는 이번 주 목표 일수를 채웠으면 true(완료 탭), 아니면 false(인증 전 탭)")
        val isCompleted: Boolean,
    ) {
        companion object {
            fun from(
                todayPromise: TodayPromiseProjection,
            ): TodayPromiseCardResponse {
                return TodayPromiseCardResponse(
                    promiseId = todayPromise.promiseId,
                    promiseTitle = todayPromise.promiseTitle,
                    groupId = todayPromise.groupId,
                    groupName = todayPromise.groupName,
                    isCompleted = todayPromise.isCompleted,
                )
            }
        }
    }
}
