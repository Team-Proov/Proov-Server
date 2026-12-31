package proov.domain.promise.dto.request

import io.swagger.v3.oas.annotations.media.Schema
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

    @field:Schema(description = "최초 저장한 시작일. 조회한 값을 그대로 보내며 변경할 수 없음")
    val startsOn: LocalDate,

    @field:Schema(description = "최초 시작일 포함 최대 84일 이내. 오늘보다 과거인 날짜로 변경할 수 없음")
    val endsOn: LocalDate,

    @field:Size(min = 1)
    val verificationMethods: Set<VerificationMethod>,
) {
    fun toCommand(
        promiseId: String,
    ): UpdatePromiseCommand {
        return UpdatePromiseCommand.of(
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
