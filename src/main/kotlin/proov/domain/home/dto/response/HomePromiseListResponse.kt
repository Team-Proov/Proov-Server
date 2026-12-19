package proov.domain.home.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.home.dto.projection.HomePromiseProjection
import proov.domain.home.dto.projection.HomeVerificationProjection
import java.time.LocalDate

// 홈의 내 공약 카드 목록이다. 오늘이 기간 안인 공약만 담는다.
class HomePromiseListResponse private constructor(
    @field:Schema(description = "회원 시간대 기준 오늘 날짜")
    val today: LocalDate,

    @field:Schema(description = "오늘이 공약 기간 안인 내 공약. 최근에 만들거나 참가한 모임의 공약부터, 같은 모임 안에서는 최근에 만든 공약부터 정렬")
    val promises: List<PromiseItem>,
) {
    companion object {
        fun from(
            today: LocalDate,
            todayPromises: List<HomePromiseProjection>,
            todayVerifications: List<HomeVerificationProjection>,
        ): HomePromiseListResponse {
            val countsByPromise = todayVerifications.groupingBy { it.promiseId }.eachCount()
            val promises = todayPromises.map { PromiseItem.from(it, countsByPromise[it.promise.id] ?: 0) }

            return HomePromiseListResponse(today, promises)
        }
    }

    // 홈의 내 공약 카드 한 장이다. 앱은 isCompletedToday로 전체, 인증 전, 완료 탭을 나누고 탭 제목의 개수는 목록에서 센다.
    class PromiseItem private constructor(
        val promiseId: String,
        val promiseTitle: String,
        val groupId: String,
        val groupName: String,
        val weeklyTargetDays: Int,
        val dailyTargetCount: Int,

        @field:Schema(description = "오늘 이 공약에 올린 인증 수")
        val todayVerificationCount: Int,

        @field:Schema(description = "누적 인증 수 / 전체 목표 수를 반올림한 정수 백분율. 최대 100")
        val achievementRate: Int,

        @field:Schema(description = "오늘 인증 수가 하루 목표 횟수 이상인지 여부. false면 인증 전, true면 완료 탭에 표시")
        val isCompletedToday: Boolean,
    ) {
        companion object {
            fun from(
                homePromise: HomePromiseProjection,
                todayVerificationCount: Int,
            ): PromiseItem {
                val promise = homePromise.promise

                // 하루 목표를 모두 채워야 완료다. 하루 두 번 목표에서 한 번만 인증했다면 아직 인증할 것이 남아 인증 전으로 둔다.
                val isCompletedToday = todayVerificationCount >= promise.dailyTargetCount

                return PromiseItem(
                    promiseId = promise.id,
                    promiseTitle = promise.title,
                    groupId = homePromise.groupId,
                    groupName = homePromise.groupName,
                    weeklyTargetDays = promise.weeklyTargetDays,
                    dailyTargetCount = promise.dailyTargetCount,
                    todayVerificationCount = todayVerificationCount,
                    achievementRate = homePromise.achievementRate(),
                    isCompletedToday = isCompletedToday,
                )
            }
        }
    }
}
