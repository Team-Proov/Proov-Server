package proov.domain.auth.dto.command

import proov.domain.user.enums.WithdrawalReason
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

class WithdrawalCommand private constructor(
    val reason: WithdrawalReason,
    val detail: String?,
) {
    companion object {
        fun of(
            reason: WithdrawalReason,
            detail: String?,
            confirmed: Boolean,
        ): WithdrawalCommand {
            if (!confirmed) {
                throw CustomException(ErrorCode.WITHDRAWAL_CONFIRMATION_REQUIRED)
            }

            return WithdrawalCommand(
                reason,
                reason.normalizeDetail(detail),
            )
        }
    }
}
