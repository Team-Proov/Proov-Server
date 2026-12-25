package proov.domain.home.dto.command

import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.LocalDate
import java.time.temporal.ChronoUnit

// 홈에서 조회할 기간이다. 시작일과 종료일을 모두 포함하며 한 번에 조회할 수 있는 일수를 제한한다.
class HomePeriodCommand private constructor(
    val startDate: LocalDate,
    val endDate: LocalDate,
) {
    companion object {
        private const val MAX_PERIOD_DAYS = 31L

        fun of(
            startDate: LocalDate,
            endDate: LocalDate,
        ): HomePeriodCommand {
            // 종료일이 시작일보다 빠르면 일수가 0 이하가 되어 함께 거절된다.
            val periodDays = ChronoUnit.DAYS.between(startDate, endDate) + 1
            if (periodDays !in 1..MAX_PERIOD_DAYS) {
                throw CustomException(ErrorCode.INVALID_INPUT)
            }

            return HomePeriodCommand(startDate, endDate)
        }
    }
}
