package proov.domain.verification.model

import proov.global.common.validation.TsidFormat
import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Instant
import java.time.format.DateTimeParseException

// 마지막 시각과 ID를 함께 전달한다. 기록은 인증 ID, 공약별 묶음은 공약 ID로 같은 시각의 순서를 정한다.
data class VerificationCursor(
    val verifiedAt: Instant,
    val id: String,
) {
    companion object {
        private val idPattern = Regex(TsidFormat.PATTERN)

        fun parse(
            cursor: String?,
        ): VerificationCursor? {
            if (cursor == null) {
                return null
            }

            val id = cursor.substringAfter('_', "")
            if (!idPattern.matches(id)) {
                throw CustomException(ErrorCode.INVALID_INPUT)
            }

            val verifiedAt = try {
                Instant.parse(cursor.substringBefore('_'))
            } catch (exception: DateTimeParseException) {
                throw CustomException(
                    ErrorCode.INVALID_INPUT,
                    cause = exception,
                )
            }

            // UTC의 네 자리 연도와 DB가 보존하는 마이크로초 범위만 페이지 경계로 허용한다.
            if (verifiedAt.epochSecond !in -62135596800L..253402300799L || verifiedAt.nano % 1_000 != 0) {
                throw CustomException(ErrorCode.INVALID_INPUT)
            }

            return VerificationCursor(verifiedAt, id)
        }
    }

    fun encode(): String {
        return "${verifiedAt}_$id"
    }
}
