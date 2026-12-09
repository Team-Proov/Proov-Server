package proov.domain.promise.repository

import java.time.ZoneId
import java.time.ZoneOffset

// PostgreSQL 시간대 이름의 고정 오프셋은 POSIX 규칙을 사용해 ISO 8601과 부호가 반대다.
internal fun ZoneId.toPostgresTimeZone(): String {
    val offset = normalized()
    if (offset !is ZoneOffset) {
        return id
    }
    if (offset == ZoneOffset.UTC) {
        return "UTC"
    }

    return "UTC${ZoneOffset.ofTotalSeconds(-offset.totalSeconds).id}"
}
