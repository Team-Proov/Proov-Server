package proov.domain.home.dto.response

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.promise.dto.PromiseAchievementResult
import java.time.LocalDate
import kotlin.math.roundToInt

// 조회 기간의 평균 달성률이다. 홈의 달성률 카드에 쓴다.
class HomeAverageAchievementResponse private constructor(
    @field:Schema(description = "조회 기간에 하루라도 진행하는 내 공약들의 조회 기간 달성률 평균(반올림한 정수). 공약마다 조회 기간의 목표 대비 조회 기간의 인증으로 계산하며 공약이 없으면 0")
    val averageAchievementRate: Int,
) {
    companion object {
        fun of(
            startDate: LocalDate,
            endDate: LocalDate,
            promiseAchievements: List<PromiseAchievementResult>,
        ): HomeAverageAchievementResponse {
            // 조회할 공약이 없으면 평균을 낼 수 없어 0으로 둔다.
            if (promiseAchievements.isEmpty()) {
                return HomeAverageAchievementResponse(0)
            }

            val averageAchievementRate = promiseAchievements
                .map {
                    it.achievementRateBetween(
                        startDate,
                        endDate,
                    )
                }
                .average()
                .roundToInt()

            return HomeAverageAchievementResponse(averageAchievementRate)
        }
    }
}
