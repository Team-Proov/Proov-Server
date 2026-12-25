package proov.domain.promise.dto.response

import com.fasterxml.jackson.annotation.JsonUnwrapped
import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.dto.projection.GroupPromiseAchievementProjection
import java.time.LocalDate

@Schema(description = "모임의 친구의 공약 탭에 표시할 공약 목록")
class FriendGroupPromiseListResponse private constructor(
    @field:Schema(description = "다른 멤버가 만든 공약. 공약 생성 최신순")
    val promises: List<FriendPromise>,

    @field:Schema(description = "친구의 공약 탭에 표시할 공약 개수")
    val promiseCount: Int,
) {
    companion object {
        // 친구의 공약 목록 응답을 만든다. today는 파사드가 응원 여부 조회에 쓴 조회 회원 시간대의 오늘이며, 공약 종료 여부도 이 날짜로 판단한다.
        fun from(
            promiseAchievements: List<GroupPromiseAchievementProjection>,
            today: LocalDate,
        ): FriendGroupPromiseListResponse {
            return FriendGroupPromiseListResponse(
                promises = promiseAchievements.map { FriendPromise.from(it, today) },
                promiseCount = promiseAchievements.size,
            )
        }
    }

    class FriendPromise private constructor(
        // 카드 필드는 펼쳐서 내려가므로 응답 모양은 cheeredToday와 isEnded가 더 붙은 카드다.
        @get:JsonUnwrapped
        val card: PromiseCardResponse,

        @field:Schema(description = "요청한 회원이 이 공약에 오늘 직접 응원을 보냈는지 여부")
        val cheeredToday: Boolean,

        @field:Schema(description = "조회한 회원 시간대의 오늘이 공약 종료일(endsOn)을 지났는지 여부. cheeredToday와 같은 날짜 기준이며 종료일 당일은 false. 끝난 공약에도 응원을 보낼 수 있음")
        val isEnded: Boolean,
    ) {
        companion object {
            fun from(
                promiseAchievement: GroupPromiseAchievementProjection,
                today: LocalDate,
            ): FriendPromise {
                // 종료일 당일까지는 인증할 수 있는 기간이라 다음 날부터 끝난 공약으로 본다. 아직 시작하지 않은 공약은 종료일도 오늘 이후라 끝나지 않았다.
                return FriendPromise(
                    card = PromiseCardResponse.from(promiseAchievement),
                    cheeredToday = promiseAchievement.cheeredToday,
                    isEnded = promiseAchievement.endsOn.isBefore(today),
                )
            }
        }
    }
}
