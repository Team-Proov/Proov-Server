package proov.domain.promise.dto.request

import jakarta.validation.constraints.Pattern
import proov.domain.promise.validation.ValidPromiseTitle
import proov.global.common.validation.TsidFormat
import java.time.LocalDate

data class SavePromiseRequest(
    @field:Pattern(regexp = TsidFormat.PATTERN)
    val groupId: String,

    @field:ValidPromiseTitle
    val title: String,

    val weeklyTargetDays: Int,

    val dailyTargetCount: Int,

    val startsOn: LocalDate,

    val endsOn: LocalDate?,
)
