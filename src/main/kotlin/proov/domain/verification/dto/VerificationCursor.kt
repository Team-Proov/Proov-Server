package proov.domain.verification.dto

import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.time.Instant
import java.time.format.DateTimeParseException

// 목록에서 마지막으로 내려준 항목의 시각과 ID다. 같은 시각의 항목도 ID로 순서를 정해 다음 페이지가 겹치거나 빠지지 않게 한다.
// 인증 내역은 인증 ID를, 공약별로 묶은 기록은 공약 ID를 담는다.
class VerificationCursor private constructor(
    val verifiedAt: Instant,
    val id: String,
) {
    companion object {
        private const val SEPARATOR = '_'
        private val MAX_VERIFIED_AT = Instant.parse("9999-12-31T23:59:59.999999Z")

        fun of(
            verifiedAt: Instant,
            id: String,
        ): VerificationCursor {
            return VerificationCursor(verifiedAt, id)
        }

        // 앱이 그대로 돌려보낸 커서 문자열을 읽는다. 서버가 내려준 형식이 아니면 입력 오류로 거절한다.
        fun parse(
            cursor: String,
        ): VerificationCursor {
            val id = cursor.substringAfter(SEPARATOR, "")
            val verifiedAt = try {
                Instant.parse(cursor.substringBefore(SEPARATOR))
            } catch (exception: DateTimeParseException) {
                throw CustomException(
                    ErrorCode.INVALID_INPUT,
                    cause = exception,
                )
            }

            // 네 자리 연도를 벗어난 시각은 DB가 조회 조건으로 받지 못한다. ID가 빠진 커서와 함께 조회 전에 걸러 낸다.
            if (id.isEmpty() || verifiedAt !in Instant.EPOCH..MAX_VERIFIED_AT) {
                throw CustomException(ErrorCode.INVALID_INPUT)
            }

            return VerificationCursor(verifiedAt, id)
        }
    }

    fun encode(): String {
        return "$verifiedAt$SEPARATOR$id"
    }
}
