package proov.domain.promise.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.dto.GroupPromiseAchievementResult
import java.time.Instant

@Schema(description = "모임의 나의 공약 탭에 표시할 공약 목록")
class MyGroupPromiseListResponse private constructor(
    // 내 공약에는 응원을 보낼 수 없어 친구 공약과 달리 응원 여부를 담지 않는다.
    @field:Schema(description = "요청한 회원이 만든 공약. 공약 생성 최신순")
    val promises: List<PromiseCardResponse>,

    @field:Schema(description = "나의 공약 탭에 표시할 공약 개수")
    val promiseCount: Int,
) {
    companion object {
        fun from(
            promiseAchievements: List<GroupPromiseAchievementResult>,
            requestedAt: Instant,
        ): MyGroupPromiseListResponse {
            return MyGroupPromiseListResponse(
                promises = promiseAchievements.map { PromiseCardResponse.from(it, requestedAt) },
                promiseCount = promiseAchievements.size,
            )
        }
    }
}
