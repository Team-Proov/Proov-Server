package proov.domain.promise.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.group.dto.GroupPromiseAchievementResult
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

    @field:Schema(description = "하루 목표까지만 센 뒤 매주 인증 수가 많은 날부터 주간 목표 일수만큼 합산해 전체 목표로 나눈 정수 백분율. 최대 100. 종료된 공약(isEnded=true)과 종료된 모임의 공약은 null")
    val achievementRate: Int?,

    @field:Schema(description = "공약 작성자 시간대의 오늘이 종료일(endsOn)을 지났는지 여부. 종료일 당일은 false. 조회한 회원의 시간대와 관계없이 같은 값")
    val isEnded: Boolean,
) {
    companion object {
        fun from(
            promiseAchievement: GroupPromiseAchievementResult,
            requestedAt: Instant,
        ): PromiseCardResponse {
            val promise = promiseAchievement.promise

            return PromiseCardResponse(
                promiseId = promise.promiseId,
                promiseTitle = promise.promiseTitle,
                authorNickname = promise.authorNickname,
                weeklyTargetDays = promise.weeklyTargetDays,
                dailyTargetCount = promise.dailyTargetCount,
                startsOn = promise.startsOn,
                endsOn = promise.endsOn,
                achievementRate = promiseAchievement.achievementRate,
                isEnded = promise.isEndedAt(requestedAt),
            )
        }
    }
}
