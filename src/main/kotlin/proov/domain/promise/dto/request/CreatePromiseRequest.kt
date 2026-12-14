package proov.domain.promise.dto.request

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import proov.domain.promise.dto.command.CreatePromiseCommand
import proov.domain.promise.enums.VerificationMethod
import proov.global.common.validation.DisplayNamePolicy
import proov.global.common.validation.ValidDisplayName
import java.time.LocalDate

data class CreatePromiseRequest(
    @field:NotBlank
    val groupId: String,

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
    fun toCommand(): CreatePromiseCommand {
        return CreatePromiseCommand.of(
            groupId,
            title,
            weeklyTargetDays,
            dailyTargetCount,
            startsOn,
            endsOn,
            verificationMethods,
        )
    }
}
