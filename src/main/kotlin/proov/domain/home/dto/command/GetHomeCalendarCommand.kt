package proov.domain.home.dto.command

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 캘린더 조회 기간이다. 기간이 끝없이 길어지지 않도록 시작일과 종료일을 포함해 최대 일수를 제한한다.
class GetHomeCalendarCommand private constructor(
    val startDate: LocalDate,
    val endDate: LocalDate,
) {
    companion object {
        const val MAX_DAYS: Long = 31

        fun of(
            startDate: LocalDate,
            endDate: LocalDate,
        ): GetHomeCalendarCommand {
            // 종료일이 시작일보다 빠르거나 최대 일수를 넘는 기간은 조회하지 않는다.
            val days = ChronoUnit.DAYS.between(startDate, endDate) + 1
            if (days !in 1..MAX_DAYS) {
                throw CustomException(ErrorCode.INVALID_INPUT)
            }

            return GetHomeCalendarCommand(startDate, endDate)
        }
    }

    val period: ClosedRange<LocalDate>
        get() = startDate..endDate
}
