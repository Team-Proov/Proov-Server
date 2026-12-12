package proov.domain.promise.dto.request

import jakarta.validation.constraints.Size
import proov.domain.promise.dto.command.UpdatePromiseCommand
import proov.domain.promise.enums.VerificationMethod
import proov.global.common.validation.DisplayNamePolicy
import proov.global.common.validation.ValidDisplayName
import java.time.LocalDate

data class UpdatePromiseRequest(
    @field:ValidDisplayName
    @field:Size(max = DisplayNamePolicy.MAX_RAW_LENGTH)
    val title: String,

    val weeklyTargetDays: Int,
    val dailyTargetCount: Int,
    val startsOn: LocalDate,
    val endsOn: LocalDate,

    @field:Size(min = 1)
    val verificationMethods: Set<VerificationMethod>,
) {
    fun toCommand(
        promiseId: String,
    ): UpdatePromiseCommand {
        return UpdatePromiseCommand.of(promiseId, title, weeklyTargetDays, dailyTargetCount, startsOn, endsOn, verificationMethods)
    }
}
