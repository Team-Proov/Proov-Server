package proov.domain.promise.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.dto.projection.GroupPromiseAchievementProjection
import java.time.Instant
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

    @field:Schema(description = "누적 인증 횟수를 전체 목표 인증 횟수로 나눠 반올림한 정수 백분율. 최대 100")
    val achievementRate: Int,

    @field:Schema(description = "공약 작성자 시간대의 오늘이 종료일(endsOn)을 지났는지 여부. 종료일 당일은 false. 조회한 회원의 시간대와 관계없이 같은 값")
    val isEnded: Boolean,
) {
    companion object {
        fun from(
            promiseAchievement: GroupPromiseAchievementProjection,
            requestedAt: Instant,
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
                isEnded = promiseAchievement.isEndedAt(requestedAt),
            )
        }
    }
}
