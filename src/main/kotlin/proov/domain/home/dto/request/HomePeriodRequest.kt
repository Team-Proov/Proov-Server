package proov.domain.home.dto.request

import io.swagger.v3.oas.annotations.Parameter
import jakarta.validation.constraints.AssertTrue
import jakarta.validation.constraints.NotNull
import org.springframework.format.annotation.DateTimeFormat
import proov.domain.home.dto.command.HomePeriodCommand
import java.time.LocalDate
import java.time.temporal.ChronoUnit

// 홈에서 기간을 정해 조회하는 API의 쿼리 파라미터다. 시작일과 종료일을 모두 포함하며 같은 날이면 하루만 조회한다.
data class HomePeriodRequest(
    @field:Parameter(
        required = true,
        description = "조회 시작일(yyyy-MM-dd). 종료일보다 늦을 수 없다",
    )
    @field:NotNull(message = "시작일은 필수입니다.")
    @field:DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    val startDate: LocalDate?,

    @field:Parameter(
        required = true,
        description = "조회 종료일(yyyy-MM-dd). 시작일을 포함해 최대 31일까지 조회한다",
    )
    @field:NotNull(message = "종료일은 필수입니다.")
    @field:DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    val endDate: LocalDate?,
) {
    // 날짜가 빠진 요청은 @NotNull이 알려 주므로 아래 두 규칙에서는 통과시킨다.
    @get:AssertTrue(message = "시작일은 종료일보다 늦을 수 없습니다.")
    val isStartDateOnOrBeforeEndDate: Boolean
        get() = startDate == null || endDate == null || startDate <= endDate

    @get:AssertTrue(message = "조회 기간은 최대 ${MAX_PERIOD_DAYS}일입니다.")
    val isPeriodWithinLimit: Boolean
        get() = startDate == null || endDate == null || ChronoUnit.DAYS.between(startDate, endDate) < MAX_PERIOD_DAYS

    // 컨트롤러의 @Valid를 통과한 뒤에 호출하므로 두 날짜가 모두 있다.
    fun toCommand(): HomePeriodCommand {
        return HomePeriodCommand.of(
            startDate!!,
            endDate!!,
        )
    }

    companion object {
        const val MAX_PERIOD_DAYS = 31
    }
}
