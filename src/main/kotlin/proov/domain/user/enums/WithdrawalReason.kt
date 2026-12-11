package proov.domain.user.enums

import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

enum class WithdrawalReason {
    NOT_USING,
    VERIFICATION_INCONVENIENT,
    FREQUENT_ERRORS,
    OTHER,
    ;

    fun normalizeDetail(
        detail: String?,
    ): String? {
        val normalizedDetail = detail?.trim()?.takeIf { it.isNotEmpty() }
        if (this == OTHER) {
            val length = normalizedDetail?.codePointCount(0, normalizedDetail.length) ?: 0
            if (length !in MIN_DETAIL_LENGTH..MAX_DETAIL_LENGTH) {
                throw CustomException(ErrorCode.WITHDRAWAL_DETAIL_INVALID)
            }
            return normalizedDetail
        }
        // 선택하지 않은 자유 서술은 개인정보를 불필요하게 수집하지 않도록 거절한다.
        if (normalizedDetail != null) {
            throw CustomException(ErrorCode.INVALID_INPUT)
        }

        return null
    }

    companion object {
        const val MIN_DETAIL_LENGTH = 15
        const val MAX_DETAIL_LENGTH = 300
    }
}
