package proov.domain.promise.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.dto.projection.GroupPromiseAchievementProjection
import java.time.LocalDate

@Schema(description = "모임 화면의 공약 카드. 나의 공약 탭과 친구의 공약 탭이 같이 쓴다")
class PromiseCardResponse private constructor(
    val promiseId: String,
    val promiseTitle: String,

    @field:Schema(description = "공약을 만든 멤버의 닉네임")
    val authorNickname: String,

    val weeklyTargetDays: Int,
    val dailyTargetCount: Int,
    val startsOn: LocalDate,
    val endsOn: LocalDate,

    @field:Schema(description = "누적 인증 횟수를 전체 목표 인증 횟수로 나눠 반올림한 정수 백분율. 하루는 하루 목표 횟수까지, 한 주(월~일)는 그 주 목표까지만 센다. 최대 100")
    val achievementRate: Int,
) {
    companion object {
        fun from(
            promiseAchievement: GroupPromiseAchievementProjection,
        ): PromiseCardResponse {
            return PromiseCardResponse(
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
