package proov.domain.user.enums

import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

enum class WithdrawalReason {
    NOT_USING,
    VERIFICATION_INCONVENIENT,
    FREQUENT_ERRORS,
    OTHER,
    ;

    companion object {
        fun ofIgnoreCase(
            value: String?,
        ): WithdrawalReason {
            return entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
                ?: throw CustomException(ErrorCode.INVALID_INPUT)
        }
    }
}
