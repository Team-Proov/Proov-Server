package proov.domain.promise.dto.response

import com.fasterxml.jackson.annotation.JsonUnwrapped
import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.dto.projection.GroupPromiseAchievementProjection
import java.time.Instant

@Schema(description = "모임의 친구의 공약 탭에 표시할 공약 목록")
class FriendGroupPromiseListResponse private constructor(
    @field:Schema(description = "다른 멤버가 만든 공약. 공약 생성 최신순")
    val promises: List<FriendPromise>,

    @field:Schema(description = "친구의 공약 탭에 표시할 공약 개수")
    val promiseCount: Int,
) {
    companion object {
        fun from(
            promiseAchievements: List<GroupPromiseAchievementProjection>,
            requestedAt: Instant,
        ): FriendGroupPromiseListResponse {
            return FriendGroupPromiseListResponse(
                promises = promiseAchievements.map { FriendPromise.from(it, requestedAt) },
                promiseCount = promiseAchievements.size,
            )
        }
    }

    class FriendPromise private constructor(
        // 카드 필드는 펼쳐서 내려가므로 응답 모양은 cheeredToday 하나가 더 붙은 카드다.
        @get:JsonUnwrapped
        val card: PromiseCardResponse,

        @field:Schema(description = "요청한 회원이 이 공약에 오늘 직접 응원을 보냈는지 여부")
        val cheeredToday: Boolean,
    ) {
        companion object {
            fun from(
                promiseAchievement: GroupPromiseAchievementProjection,
                requestedAt: Instant,
            ): FriendPromise {
                return FriendPromise(
                    card = PromiseCardResponse.from(promiseAchievement, requestedAt),
                    cheeredToday = promiseAchievement.cheeredToday,
                )
            }
        }
    }
}
