package proov.domain.promise.dto.command

import proov.domain.promise.enums.VerificationMethod
import java.time.LocalDate

class CreatePromiseCommand private constructor(
    val groupId: String,
    val title: String,
    val weeklyTargetDays: Int,
    val dailyTargetCount: Int,
    val startsOn: LocalDate,
    val endsOn: LocalDate,
    val verificationMethods: Set<VerificationMethod>,
) {
    companion object {
        fun of(
            groupId: String,
            title: String,
            weeklyTargetDays: Int,
            dailyTargetCount: Int,
            startsOn: LocalDate,
            endsOn: LocalDate,
            verificationMethods: Set<VerificationMethod>,
        ): CreatePromiseCommand {
            return CreatePromiseCommand(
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
}
