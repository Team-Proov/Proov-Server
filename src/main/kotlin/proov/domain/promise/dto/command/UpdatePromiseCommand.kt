package proov.domain.promise.dto.command

import proov.domain.promise.enums.VerificationMethod
import java.time.LocalDate

class UpdatePromiseCommand private constructor(
    val promiseId: String,
    val title: String,
    val weeklyTargetDays: Int,
    val dailyTargetCount: Int,
    val startsOn: LocalDate,
    val endsOn: LocalDate,
    val verificationMethods: Set<VerificationMethod>,
) {
    companion object {
        fun of(
            promiseId: String,
            title: String,
            weeklyTargetDays: Int,
            dailyTargetCount: Int,
            startsOn: LocalDate,
            endsOn: LocalDate,
            verificationMethods: Set<VerificationMethod>,
        ): UpdatePromiseCommand {
            return UpdatePromiseCommand(
                promiseId,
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
