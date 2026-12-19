package proov.domain.group.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.dto.projection.GroupPromiseAchievementProjection
import java.time.LocalDate

@Schema(description = "모임의 나의 공약 탭에 표시할 공약 목록")
class MyGroupPromiseListResponse private constructor(
    @field:Schema(description = "요청한 회원이 만든 공약. 공약 생성 최신순")
    val promises: List<MyPromise>,
) {
    companion object {
        fun from(
            promiseAchievements: List<GroupPromiseAchievementProjection>,
            myGroupMemberId: String,
        ): MyGroupPromiseListResponse {
            val myPromises = promiseAchievements.filter { it.groupMemberId == myGroupMemberId }

            return MyGroupPromiseListResponse(myPromises.map(MyPromise::from))
        }
    }

    // 내 공약에는 응원을 보낼 수 없어 친구 공약 카드와 달리 응원 여부를 담지 않는다.
    class MyPromise private constructor(
        val promiseId: String,
        val promiseTitle: String,
        val authorNickname: String,
        val weeklyTargetDays: Int,
        val dailyTargetCount: Int,
        val startsOn: LocalDate,
        val endsOn: LocalDate,

        @field:Schema(description = "누적 인증 횟수를 전체 목표 인증 횟수로 나눠 반올림한 정수 백분율. 최대 100")
        val achievementRate: Int,
    ) {
        companion object {
            fun from(
                promiseAchievement: GroupPromiseAchievementProjection,
            ): MyPromise {
                return MyPromise(
                    promiseId = promiseAchievement.promiseId,
                    promiseTitle = promiseAchievement.promiseTitle,
                    authorNickname = promiseAchievement.authorNickname,
                    weeklyTargetDays = promiseAchievement.weeklyTargetDays,
                    dailyTargetCount = promiseAchievement.dailyTargetCount,
                    startsOn = promiseAchievement.startsOn,
                    endsOn = promiseAchievement.endsOn,
                    achievementRate = promiseAchievement.achievementRate(),
                )
            }
        }
    }
}
