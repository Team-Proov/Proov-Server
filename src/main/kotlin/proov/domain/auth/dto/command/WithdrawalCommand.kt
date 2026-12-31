package proov.domain.auth.dto.command

import proov.domain.user.enums.WithdrawalReason

class WithdrawalCommand private constructor(
    val reason: WithdrawalReason,

    // 기타 이유일 때만 값이 있다. 앞뒤 공백을 정리하고 길이를 확인한 값이다.
    val detail: String?,
) {
    companion object {
        fun of(
            reason: WithdrawalReason,
            detail: String?,
        ): WithdrawalCommand {
            return WithdrawalCommand(reason, detail)
        }
    }
}
