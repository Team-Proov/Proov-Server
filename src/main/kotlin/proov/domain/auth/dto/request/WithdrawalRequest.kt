package proov.domain.auth.dto.request

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import proov.domain.auth.dto.command.WithdrawalCommand
import proov.domain.user.enums.WithdrawalReason
import proov.global.common.extension.ofIgnoreCase
import proov.global.common.validation.ValidEnum

class WithdrawalRequest(
    @field:NotBlank
    @field:ValidEnum(WithdrawalReason::class)
    val reason: String,

    @field:Size(max = WithdrawalReason.MAX_DETAIL_LENGTH * 2)
    val detail: String? = null,

    val confirmed: Boolean,
) {
    fun toCommand(): WithdrawalCommand {
        return WithdrawalCommand.of(
            ofIgnoreCase<WithdrawalReason>(reason),
            detail,
            confirmed,
        )
    }
}
