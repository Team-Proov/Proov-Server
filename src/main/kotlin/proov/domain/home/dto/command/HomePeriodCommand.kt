package proov.domain.home.dto.command

import java.time.LocalDate

// 홈에서 조회할 기간이다. 시작일과 종료일을 모두 포함한다.
class HomePeriodCommand private constructor(
    val startDate: LocalDate,
    val endDate: LocalDate,
) {
    companion object {
        fun of(
            startDate: LocalDate,
            endDate: LocalDate,
        ): HomePeriodCommand {
            return HomePeriodCommand(startDate, endDate)
        }
    }
}
