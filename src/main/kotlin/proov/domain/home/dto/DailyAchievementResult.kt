package proov.domain.home.dto

import io.swagger.v3.oas.annotations.media.Schema
import proov.domain.promise.dto.PromiseAchievementResult
import java.time.LocalDate
import kotlin.math.roundToInt

// 홈 캘린더의 하루다. 그날 공약마다 구한 달성률을 평균 낸다.
class DailyAchievementResult private constructor(
    val date: LocalDate,

    @field:Schema(description = "그날 공약들의 달성률 평균(0~100). 주 n일 공약은 인증한 날에만 넣고, 넣을 공약이 없으면 0")
    val achievementRate: Int,
) {
    companion object {
        // 그날의 공약별 달성 비율을 같은 비중으로 평균 내어 캘린더에 표시할 정수 퍼센트로 바꾼다.
        fun of(
            date: LocalDate,
            promiseAchievements: List<PromiseAchievementResult>,
        ): DailyAchievementResult {
            // null인 공약은 평균의 분자와 분모에서 모두 빠진다. 달성 비율이 0인 공약은 개수에 포함한다.
            val achievementRatios = promiseAchievements.mapNotNull { it.achievementRatioOn(date) }

            // 계산할 공약이 없는 날도 캘린더에 0%로 표시한다.
            val achievementRate = if (achievementRatios.isEmpty()) {
                0
            } else {
                // 공약별 반올림 오차가 쌓이지 않도록 평균을 퍼센트로 바꾼 뒤 한 번만 반올림한다.
                (achievementRatios.average() * 100).roundToInt()
            }

            return DailyAchievementResult(date, achievementRate)
        }
    }
}
