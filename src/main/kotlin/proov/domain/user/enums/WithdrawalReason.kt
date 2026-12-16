package proov.domain.user.enums

import proov.global.exception.CustomException
import proov.global.exception.ErrorCode

// 탈퇴 화면에서 하나를 고르는 탈퇴 이유다. 기타를 고른 경우에만 직접 쓴 내용을 함께 받는다.
enum class WithdrawalReason {
    NOT_USING,
    VERIFICATION_INCONVENIENT,
    FREQUENT_ERRORS,
    OTHER,
    ;

    // 요청과 저장이 같은 규칙을 쓰도록 상세 사유의 공백 정리와 길이 검사를 한곳에서 한다.
    fun normalizeDetail(
        detail: String?,
    ): String? {
        val normalizedDetail = detail?.trim()?.takeIf { it.isNotEmpty() }

        // 기타 사유는 화면의 글자 수와 맞도록 UTF-16 길이가 아닌 코드 포인트로 15~300자를 센다.
        if (this == OTHER) {
            val detailLength = normalizedDetail?.codePointCount(0, normalizedDetail.length) ?: 0
            if (detailLength !in MIN_DETAIL_LENGTH..MAX_DETAIL_LENGTH) {
                throw CustomException(ErrorCode.WITHDRAWAL_DETAIL_INVALID)
            }

            return normalizedDetail
        }

        // 기타가 아닌 이유에 딸려 온 자유 서술은 필요 없는 개인정보가 될 수 있어 저장하지 않고 거절한다.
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
