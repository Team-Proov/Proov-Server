package proov.global.common.pagination

import proov.global.exception.CustomException
import proov.global.exception.ErrorCode
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64

// 시각과 문자열 ID의 내림차순 목록에서 마지막으로 반환한 위치다. 특정 도메인이나 TSID 형식에 의존하지 않는다.
class TimeCursor private constructor(
    val timestamp: Instant,
    val id: String,
) {
    companion object {
        private const val MICROS_PER_SECOND = 1_000_000L
        private const val NANOS_PER_MICRO = 1_000L

        fun of(
            timestamp: Instant,
            id: String,
        ): TimeCursor {
            return TimeCursor(timestamp, id)
        }

        fun parse(
            value: String,
        ): TimeCursor {
            try {
                val payload = ByteBuffer.wrap(Base64.getUrlDecoder().decode(value))
                require(payload.remaining() > Long.SIZE_BYTES)

                // 양수 마이크로초 정수는 애플리케이션의 시각과 PostgreSQL timestamp 범위 안에서 표현된다.
                val epochMicros = payload.long
                require(epochMicros >= 0)
                val epochSecond = epochMicros / MICROS_PER_SECOND
                val nanoAdjustment = epochMicros % MICROS_PER_SECOND * NANOS_PER_MICRO
                val timestamp = Instant.ofEpochSecond(epochSecond, nanoAdjustment)
                val id = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(payload).toString()
                require(id.isNotBlank() && id.none(Char::isISOControl))

                return TimeCursor(timestamp, id)
            } catch (exception: IllegalArgumentException) {
                throw CustomException(
                    ErrorCode.INVALID_INPUT,
                    cause = exception,
                )
            } catch (exception: CharacterCodingException) {
                throw CustomException(
                    ErrorCode.INVALID_INPUT,
                    cause = exception,
                )
            }
        }
    }

    fun encode(): String {
        val wholeSecondMicros = Math.multiplyExact(timestamp.epochSecond, MICROS_PER_SECOND)
        val fractionMicros = timestamp.nano / NANOS_PER_MICRO
        val epochMicros = Math.addExact(wholeSecondMicros, fractionMicros)
        val idBytes = id.toByteArray(StandardCharsets.UTF_8)
        val payload = ByteBuffer.allocate(Long.SIZE_BYTES + idBytes.size).putLong(epochMicros).put(idBytes).array()

        return Base64.getUrlEncoder().withoutPadding().encodeToString(payload)
    }
}
